(() => {
  var __defProp = Object.defineProperty;
  var __getOwnPropDesc = Object.getOwnPropertyDescriptor;
  var __getOwnPropNames = Object.getOwnPropertyNames;
  var __hasOwnProp = Object.prototype.hasOwnProperty;
  var __esm = (fn, res) => function __init() {
    return fn && (res = (0, fn[__getOwnPropNames(fn)[0]])(fn = 0)), res;
  };
  var __export = (target, all) => {
    for (var name in all)
      __defProp(target, name, { get: all[name], enumerable: true });
  };
  var __copyProps = (to, from, except, desc) => {
    if (from && typeof from === "object" || typeof from === "function") {
      for (let key of __getOwnPropNames(from))
        if (!__hasOwnProp.call(to, key) && key !== except)
          __defProp(to, key, { get: () => from[key], enumerable: !(desc = __getOwnPropDesc(from, key)) || desc.enumerable });
    }
    return to;
  };
  var __toCommonJS = (mod) => __copyProps(__defProp({}, "__esModule", { value: true }), mod);

  // src/preload/web/diag.ts
  function normalizePath(url) {
    let p = String(url || "");
    const m = p.match(/^https?:\/\/[^/]+(\/.*)$/);
    if (m) p = m[1];
    else if (!p.startsWith("/")) return "";
    return p.split("?")[0];
  }
  function recordAuthx(url, authx) {
    if (!authx || authx === "undefined" || authx === "null") return;
    const path = normalizePath(url);
    if (!path) return;
    for (let i = authxMap.length - 1; i >= 0; i--) {
      if (authxMap[i].path === path) {
        authxMap[i].authx = authx;
        return;
      }
    }
    if (authxMap.length > 200) authxMap.shift();
    authxMap.push({ path, authx });
    push("[diag] captured Authx for " + path);
  }
  function installCapture() {
    try {
      const xo = XMLHttpRequest.prototype.open;
      const xs = XMLHttpRequest.prototype.setRequestHeader;
      XMLHttpRequest.prototype.open = function(method, url, ...rest) {
        try {
          this.__fntvUrl = String(url);
        } catch (_) {
        }
        return xo.apply(this, [method, url, ...rest]);
      };
      XMLHttpRequest.prototype.setRequestHeader = function(n, v) {
        try {
          if (String(n).toLowerCase() === "authx") recordAuthx(this.__fntvUrl || "", String(v));
        } catch (_) {
        }
        return xs.apply(this, [n, v]);
      };
    } catch (_) {
    }
    try {
      const fo = window.fetch.bind(window);
      const stripBadAuthx = (hs) => {
        let stripped = false;
        if (hs && typeof hs === "object" && !Array.isArray(hs) && typeof hs.forEach !== "function") {
          for (const k of Object.keys(hs)) {
            if (k.toLowerCase() === "authx") {
              const v = hs[k];
              if (v === void 0 || v === null || v === "" || v === "undefined") {
                delete hs[k];
                stripped = true;
              }
            }
          }
        }
        return stripped;
      };
      window.fetch = (input, init) => {
        try {
          const url = typeof input === "string" ? input : input && input.url || "";
          let authx = "";
          const hs = init && init.headers;
          if (hs) {
            if (typeof hs.forEach === "function") {
              hs.forEach((v, k) => {
                if (String(k).toLowerCase() === "authx") authx = String(v);
              });
            } else if (Array.isArray(hs)) {
              for (const kv of hs) if (String(kv[0]).toLowerCase() === "authx") authx = String(kv[1]);
            } else {
              for (const k of Object.keys(hs)) if (k.toLowerCase() === "authx") authx = String(hs[k]);
            }
          }
          recordAuthx(url, authx);
          if (stripBadAuthx(init && init.headers)) push("[diag] stripped bad Authx for " + url);
        } catch (_) {
        }
        return fo(input, init);
      };
    } catch (_) {
    }
  }
  function fmt(a) {
    return a.map((x) => {
      if (typeof x === "string") return x;
      try {
        return JSON.stringify(x);
      } catch (_) {
        return String(x);
      }
    }).join(" ");
  }
  function push(line) {
    if (buf.length > 500) buf.splice(0, buf.length - 500);
    let t2 = "";
    try {
      t2 = (/* @__PURE__ */ new Date()).toISOString().slice(11, 23);
    } catch (_) {
    }
    buf.push(t2 + " " + line);
    if (buf.length >= 20) flush();
    else if (!timer) timer = setTimeout(flush, 2e3);
  }
  function flush() {
    if (timer) {
      clearTimeout(timer);
      timer = null;
    }
    if (!buf.length) return;
    const body = buf.splice(0).join("\n");
    try {
      fetch(API, { method: "POST", body, headers: { "Content-Type": "text/plain; charset=utf-8" } }).catch(() => {
      });
    } catch (_) {
    }
  }
  function installDiag() {
    installCapture();
    const orig = {
      log: console.log.bind(console),
      warn: console.warn.bind(console),
      error: console.error.bind(console)
    };
    const wrap = (origFn, level) => (...args) => {
      try {
        const s = fmt(args);
        if (level === "error" || s.startsWith("[EmbyWall]") || s.startsWith("[fntv")) {
          push("[" + level + "] " + s);
        }
      } catch (_) {
      }
      origFn(...args);
    };
    console.log = wrap(orig.log, "log");
    console.warn = wrap(orig.warn, "warn");
    console.error = wrap(orig.error, "error");
    try {
      window.addEventListener("error", (e) => {
        push("[onerror] " + (e.message || String(e)) + " @" + (e.filename || "") + ":" + (e.lineno || ""));
      });
      window.addEventListener("unhandledrejection", (e) => {
        const r = e.reason;
        push("[unhandledrejection] " + (r && (r.stack || r.message) || String(r)));
      });
      window.addEventListener("beforeunload", flush);
    } catch (_) {
    }
    push("[diag] installed @" + location.href);
  }
  var API, buf, timer, authxMap;
  var init_diag = __esm({
    "src/preload/web/diag.ts"() {
      API = "/app/fntvplus/api/client-log";
      buf = [];
      timer = null;
      authxMap = [];
    }
  });

  // src/shim/md5.ts
  function safeAdd(x, y) {
    const lsw = (x & 65535) + (y & 65535);
    const msw = (x >> 16) + (y >> 16) + (lsw >> 16);
    return msw << 16 | lsw & 65535;
  }
  function bitRotateLeft(num, cnt) {
    return num << cnt | num >>> 32 - cnt;
  }
  function md5cmn(q, a, b, x, s, t2) {
    return safeAdd(bitRotateLeft(safeAdd(safeAdd(a, q), safeAdd(x, t2)), s), b);
  }
  function md5ff(a, b, c, d, x, s, t2) {
    return md5cmn(b & c | ~b & d, a, b, x, s, t2);
  }
  function md5gg(a, b, c, d, x, s, t2) {
    return md5cmn(b & d | c & ~d, a, b, x, s, t2);
  }
  function md5hh(a, b, c, d, x, s, t2) {
    return md5cmn(b ^ c ^ d, a, b, x, s, t2);
  }
  function md5ii(a, b, c, d, x, s, t2) {
    return md5cmn(c ^ (b | ~d), a, b, x, s, t2);
  }
  function getOutputLength(inputLength8) {
    return (inputLength8 + 64 >>> 9 << 4) + 14 + 1;
  }
  function wordsToMd5(x, len) {
    const xpad = new Uint32Array(getOutputLength(len)).fill(0);
    xpad.set(x);
    xpad[len >> 5] |= 128 << len % 32;
    xpad[xpad.length - 1] = len;
    x = xpad;
    let a = 1732584193;
    let b = -271733879;
    let c = -1732584194;
    let d = 271733878;
    for (let i = 0; i < x.length; i += 16) {
      const olda = a;
      const oldb = b;
      const oldc = c;
      const oldd = d;
      a = md5ff(a, b, c, d, x[i], 7, -680876936);
      d = md5ff(d, a, b, c, x[i + 1], 12, -389564586);
      c = md5ff(c, d, a, b, x[i + 2], 17, 606105819);
      b = md5ff(b, c, d, a, x[i + 3], 22, -1044525330);
      a = md5ff(a, b, c, d, x[i + 4], 7, -176418897);
      d = md5ff(d, a, b, c, x[i + 5], 12, 1200080426);
      c = md5ff(c, d, a, b, x[i + 6], 17, -1473231341);
      b = md5ff(b, c, d, a, x[i + 7], 22, -45705983);
      a = md5ff(a, b, c, d, x[i + 8], 7, 1770035416);
      d = md5ff(d, a, b, c, x[i + 9], 12, -1958414417);
      c = md5ff(c, d, a, b, x[i + 10], 17, -42063);
      b = md5ff(b, c, d, a, x[i + 11], 22, -1990404162);
      a = md5ff(a, b, c, d, x[i + 12], 7, 1804603682);
      d = md5ff(d, a, b, c, x[i + 13], 12, -40341101);
      c = md5ff(c, d, a, b, x[i + 14], 17, -1502002290);
      b = md5ff(b, c, d, a, x[i + 15], 22, 1236535329);
      a = md5gg(a, b, c, d, x[i + 1], 5, -165796510);
      d = md5gg(d, a, b, c, x[i + 6], 9, -1069501632);
      c = md5gg(c, d, a, b, x[i + 11], 14, 643717713);
      b = md5gg(b, c, d, a, x[i], 20, -373897302);
      a = md5gg(a, b, c, d, x[i + 5], 5, -701558691);
      d = md5gg(d, a, b, c, x[i + 10], 9, 38016083);
      c = md5gg(c, d, a, b, x[i + 15], 14, -660478335);
      b = md5gg(b, c, d, a, x[i + 4], 20, -405537848);
      a = md5gg(a, b, c, d, x[i + 9], 5, 568446438);
      d = md5gg(d, a, b, c, x[i + 14], 9, -1019803690);
      c = md5gg(c, d, a, b, x[i + 3], 14, -187363961);
      b = md5gg(b, c, d, a, x[i + 8], 20, 1163531501);
      a = md5gg(a, b, c, d, x[i + 13], 5, -1444681467);
      d = md5gg(d, a, b, c, x[i + 2], 9, -51403784);
      c = md5gg(c, d, a, b, x[i + 7], 14, 1735328473);
      b = md5gg(b, c, d, a, x[i + 12], 20, -1926607734);
      a = md5hh(a, b, c, d, x[i + 5], 4, -378558);
      d = md5hh(d, a, b, c, x[i + 8], 11, -2022574463);
      c = md5hh(c, d, a, b, x[i + 11], 16, 1839030562);
      b = md5hh(b, c, d, a, x[i + 14], 23, -35309556);
      a = md5hh(a, b, c, d, x[i + 1], 4, -1530992060);
      d = md5hh(d, a, b, c, x[i + 4], 11, 1272893353);
      c = md5hh(c, d, a, b, x[i + 7], 16, -155497632);
      b = md5hh(b, c, d, a, x[i + 10], 23, -1094730640);
      a = md5hh(a, b, c, d, x[i + 13], 4, 681279174);
      d = md5hh(d, a, b, c, x[i], 11, -358537222);
      c = md5hh(c, d, a, b, x[i + 3], 16, -722521979);
      b = md5hh(b, c, d, a, x[i + 6], 23, 76029189);
      a = md5hh(a, b, c, d, x[i + 9], 4, -640364487);
      d = md5hh(d, a, b, c, x[i + 12], 11, -421815835);
      c = md5hh(c, d, a, b, x[i + 15], 16, 530742520);
      b = md5hh(b, c, d, a, x[i + 2], 23, -995338651);
      a = md5ii(a, b, c, d, x[i], 6, -198630844);
      d = md5ii(d, a, b, c, x[i + 7], 10, 1126891415);
      c = md5ii(c, d, a, b, x[i + 14], 15, -1416354905);
      b = md5ii(b, c, d, a, x[i + 5], 21, -57434055);
      a = md5ii(a, b, c, d, x[i + 12], 6, 1700485571);
      d = md5ii(d, a, b, c, x[i + 3], 10, -1894986606);
      c = md5ii(c, d, a, b, x[i + 10], 15, -1051523);
      b = md5ii(b, c, d, a, x[i + 1], 21, -2054922799);
      a = md5ii(a, b, c, d, x[i + 8], 6, 1873313359);
      d = md5ii(d, a, b, c, x[i + 15], 10, -30611744);
      c = md5ii(c, d, a, b, x[i + 6], 15, -1560198380);
      b = md5ii(b, c, d, a, x[i + 13], 21, 1309151649);
      a = md5ii(a, b, c, d, x[i + 4], 6, -145523070);
      d = md5ii(d, a, b, c, x[i + 11], 10, -1120210379);
      c = md5ii(c, d, a, b, x[i + 2], 15, 718787259);
      b = md5ii(b, c, d, a, x[i + 9], 21, -343485551);
      a = safeAdd(a, olda);
      b = safeAdd(b, oldb);
      c = safeAdd(c, oldc);
      d = safeAdd(d, oldd);
    }
    return Uint32Array.of(a, b, c, d);
  }
  function uint8ToUint32(input) {
    if (input.length === 0) return new Uint32Array();
    const output = new Uint32Array(getOutputLength(input.length * 8)).fill(0);
    for (let i = 0; i < input.length; i++) {
      output[i >> 2] |= (input[i] & 255) << i % 4 * 8;
    }
    return output;
  }
  function bytesToHex(bytes) {
    let out = "";
    for (let i = 0; i < bytes.length; i++) out += bytes[i].toString(16).padStart(2, "0");
    return out;
  }
  function md5(s) {
    const bytes = new TextEncoder().encode(String(s));
    const words = uint8ToUint32(bytes);
    const md5Words = wordsToMd5(words, bytes.length * 8);
    const out = new Uint8Array(md5Words.length * 4);
    for (let i = 0; i < out.length; i++) out[i] = md5Words[i >> 2] >>> i % 4 * 8 & 255;
    return bytesToHex(out);
  }
  var init_md5 = __esm({
    "src/shim/md5.ts"() {
    }
  });

  // src/shim/electron.js
  var electron_exports = {};
  __export(electron_exports, {
    ipcRenderer: () => ipcRenderer,
    shell: () => shell
  });
  function genAuthx(url, data) {
    const nonce = String(Math.floor(Math.random() * (1e6 - 1e5) + 1e5));
    const timestamp = Date.now().toString();
    const dataJson = data ? JSON.stringify(data) : "";
    const signStr = [AUTHX_KEY, String(url), nonce, timestamp, md5(dataJson), AUTHX_SECRET].join("_");
    return "nonce=" + nonce + "&timestamp=" + timestamp + "&sign=" + md5(signStr);
  }
  function loadSettings() {
    try {
      return JSON.parse(localStorage.getItem(LS_KEY) || "{}");
    } catch {
      return {};
    }
  }
  function saveSettings(s) {
    try {
      localStorage.setItem(LS_KEY, JSON.stringify(s));
    } catch {
    }
  }
  var AUTHX_KEY, AUTHX_SECRET, LS_KEY, ipcRenderer, shell;
  var init_electron = __esm({
    "src/shim/electron.js"() {
      init_diag();
      init_md5();
      AUTHX_KEY = "<REDACTED_FN_AUTHX_KEY>";
      AUTHX_SECRET = "<REDACTED_FN_AUTHX_SECRET>";
      LS_KEY = "fntv:electron-settings";
      ipcRenderer = {
        invoke(channel, ...args) {
          if (channel === "settings:get") return Promise.resolve(loadSettings());
          if (typeof channel === "string" && channel.startsWith("settings:set-")) {
            const key = channel.replace("settings:set-", "");
            const s = loadSettings();
            s[key] = args[0];
            saveSettings(s);
            return Promise.resolve();
          }
          if (channel === "settings:list-changelogs") return Promise.resolve([]);
          if (channel === "settings:read-changelog") return Promise.resolve({ content: "" });
          if (channel === "settings:check-update") return Promise.resolve();
          if (channel === "get-version") return Promise.resolve({ version: "0.0.0-web" });
          if (channel === "fnos-gen-authx") {
            return Promise.resolve(genAuthx(String(args[0] || ""), args[1]));
          }
          if (channel === "app:open-external") {
            try {
              window.open(String(args[0] || ""), "_blank", "noopener");
            } catch {
            }
            return Promise.resolve();
          }
          if (channel === "app:qr-image") {
            return fetch("/app/fntvplus/qrcode.png").then((r) => r.ok ? r.blob() : Promise.reject(new Error("http " + r.status))).then((blob) => new Promise((resolve) => {
              const fr = new FileReader();
              fr.onload = () => resolve({ ok: true, dataUri: fr.result });
              fr.onerror = () => resolve({ ok: false });
              fr.readAsDataURL(blob);
            })).catch(() => Promise.resolve({ ok: false }));
          }
          return Promise.resolve(void 0);
        },
        send() {
        },
        on(channel, cb) {
          if (channel === "debug-filter" && typeof cb === "function") {
            setTimeout(() => {
              try {
                cb({}, { enabled: true, components: {} });
              } catch {
              }
            }, 0);
          }
          return () => {
          };
        },
        once(channel, cb) {
          if (channel === "version-info") {
            try {
              cb({}, { version: "0.0.0-web" });
            } catch {
            }
          }
          return () => {
          };
        },
        removeListener() {
        },
        removeAllListeners() {
        }
      };
      shell = {
        openExternal() {
        },
        openPath() {
        },
        showItemInFolder() {
        }
      };
    }
  });

  // src/web-entry.ts
  init_diag();

  // src/preload/plugins/embyWall/modals/feedback.ts
  init_electron();
  var ABOUT_LINK_URL = "https://github.com/YDMY007/Fntv-Plus";
  var FEEDBACK_LINK_URL = "https://wj.qq.com/s2/27390788/787a/";
  var QQ_GROUP_URL = "https://qm.qq.com/q/dUnIQVvoIw";
  var openFeedbackModal = async () => {
    let modal = document.getElementById("fnos-feedback-modal");
    if (!modal) {
      modal = document.createElement("div");
      modal.id = "fnos-feedback-modal";
      modal.setAttribute("data-fnos-ui", "1");
      modal.style.cssText = "position:fixed;z-index:2147483701;inset:0;display:none;align-items:center;justify-content:center;background:rgba(0,0,0,.5);";
      modal.addEventListener("click", (e) => {
        if (e.target === modal) modal.style.display = "none";
      });
      const card = document.createElement("div");
      card.style.cssText = "width:300px;border-radius:18px;padding:24px;color:var(--fnos-ui-text);background:var(--fnos-ui-panel-bg)!important;border:1px solid var(--fnos-ui-border-outer);box-shadow:0 18px 50px rgba(80,60,120,.28),0 4px 16px rgba(80,60,120,.14);backdrop-filter:blur(30px) saturate(150%);-webkit-backdrop-filter:blur(30px) saturate(150%);text-align:center;";
      card.innerHTML = '<div id="fnos-feedback-back" style="display:flex;align-items:center;gap:6px;margin-bottom:16px;cursor:pointer;font-size:13px;font-weight:600;color:var(--fnos-ui-pill-text);"><span style="font-size:17px;line-height:1;">\u2190</span><span>\u8FD4\u56DE</span></div><div style="font-size:20px;font-weight:800;color:var(--fnos-ui-pill-text);margin-bottom:6px;">\u{1F4AC} \u610F\u89C1\u53CD\u9988</div><div style="font-size:12.5px;line-height:1.7;color:var(--fnos-ui-text);opacity:.82;margin-bottom:16px;">\u6B22\u8FCE\u626B\u7801\u586B\u5199\u95EE\u5377\uFF0C\u5411\u6211\u4EEC\u53CD\u9988\u4F7F\u7528\u4F53\u9A8C\u4E0E\u5EFA\u8BAE\u3002</div><div id="fnos-feedback-qr" style="width:180px;height:180px;margin:0 auto 14px;background:#fff;border-radius:12px;overflow:hidden;display:flex;align-items:center;justify-content:center;"></div><div style="font-size:11px;opacity:.65;margin-bottom:14px;">\u626B\u7801\u53C2\u4E0E\u7528\u6237\u8C03\u7814</div><a id="fnos-feedback-link" href="' + FEEDBACK_LINK_URL + '" style="display:inline-block;font-size:13px;font-weight:700;color:var(--fnos-ui-pill-text);text-decoration:none;padding:8px 20px;border-radius:10px;background:var(--fnos-ui-pill-bg)!important;border:1px solid var(--fnos-ui-pill-border);transition:background .15s,transform .1s;">\u{1F517} \u7528\u6237\u8C03\u7814\u95EE\u5377</a>';
      modal.appendChild(card);
      document.body.appendChild(modal);
      document.getElementById("fnos-feedback-back").addEventListener("click", (e) => {
        e.preventDefault();
        e.stopPropagation();
        modal.style.display = "none";
        const choice = document.getElementById("fnos-feedback-choice-modal");
        if (choice) choice.style.display = "flex";
      });
      document.getElementById("fnos-feedback-link").addEventListener("click", async (e) => {
        e.preventDefault();
        e.stopPropagation();
        try {
          await ipcRenderer.invoke("app:open-external", FEEDBACK_LINK_URL);
        } catch (_) {
        }
      });
      const flink = document.getElementById("fnos-feedback-link");
      flink.onmouseenter = () => {
        flink.style.transform = "scale(1.03)";
        flink.style.background = "var(--fnos-ui-pill-hover)!important";
        flink.style.color = "#fff";
      };
      flink.onmouseleave = () => {
        flink.style.transform = "";
        flink.style.background = "var(--fnos-ui-pill-bg)!important";
        flink.style.color = "var(--fnos-ui-pill-text)";
      };
    }
    modal.style.display = "flex";
    const qrBox = document.getElementById("fnos-feedback-qr");
    if (qrBox && !qrBox.querySelector("img")) {
      try {
        const res = await ipcRenderer.invoke("app:qr-image");
        if (res && res.ok && res.dataUri) {
          const img = document.createElement("img");
          img.src = res.dataUri;
          img.style.cssText = "width:100%;height:100%;object-fit:contain;display:block;";
          qrBox.appendChild(img);
        } else {
          qrBox.textContent = "QR";
        }
      } catch (e) {
        qrBox.textContent = "QR";
      }
    }
  };
  var openFeedbackChoiceModal = () => {
    let modal = document.getElementById("fnos-feedback-choice-modal");
    if (!modal) {
      modal = document.createElement("div");
      modal.id = "fnos-feedback-choice-modal";
      modal.setAttribute("data-fnos-ui", "1");
      modal.style.cssText = "position:fixed;z-index:2147483702;inset:0;display:none;align-items:center;justify-content:center;background:rgba(0,0,0,.5);";
      modal.addEventListener("click", (e) => {
        if (e.target === modal) modal.style.display = "none";
      });
      const card = document.createElement("div");
      card.style.cssText = "width:320px;border-radius:18px;padding:22px;color:var(--fnos-ui-text);background:var(--fnos-ui-panel-bg)!important;border:1px solid var(--fnos-ui-border-outer);box-shadow:0 18px 50px rgba(80,60,120,.28),0 4px 16px rgba(80,60,120,.14);backdrop-filter:blur(30px) saturate(150%);-webkit-backdrop-filter:blur(30px) saturate(150%);";
      card.innerHTML = '<div style="font-size:19px;font-weight:800;color:var(--fnos-ui-pill-text);margin-bottom:4px;">\u8F6F\u4EF6\u53CD\u9988\u5EFA\u8BAE</div><div style="font-size:12.5px;line-height:1.6;color:var(--fnos-ui-text);opacity:.8;margin-bottom:16px;">\u8BF7\u9009\u62E9\u53CD\u9988\u65B9\u5F0F\uFF1A</div>';
      const optSurvey = document.createElement("button");
      optSurvey.type = "button";
      optSurvey.style.cssText = "display:flex;flex-direction:column;align-items:center;gap:3px;width:100%;box-sizing:border-box;padding:14px 16px;margin-bottom:12px;border-radius:14px;cursor:pointer;text-align:center;background:var(--fnos-ui-input-bg)!important;border:1px solid var(--fnos-ui-border3);color:var(--fnos-ui-text);transition:background .15s,border-color .15s;";
      optSurvey.innerHTML = '<div style="font-size:14px;font-weight:700;">\u{1F4DD} \u7528\u6237\u8C03\u7814\u95EE\u5377</div><div style="font-size:11.5px;opacity:.7;">\u586B\u5199\u95EE\u5377\uFF0C\u53CD\u9988\u4F7F\u7528\u4F53\u9A8C\u4E0E\u5EFA\u8BAE</div>';
      optSurvey.addEventListener("click", () => {
        if (modal) modal.style.display = "none";
        openFeedbackModal();
      });
      const optQQ = document.createElement("button");
      optQQ.type = "button";
      optQQ.style.cssText = "display:flex;flex-direction:column;align-items:center;gap:3px;width:100%;box-sizing:border-box;padding:14px 16px;border-radius:14px;cursor:pointer;text-align:center;background:var(--fnos-ui-input-bg)!important;border:1px solid var(--fnos-ui-border3);color:var(--fnos-ui-text);transition:background .15s,border-color .15s;";
      optQQ.innerHTML = '<div style="font-size:14px;font-weight:700;">\u{1F4AC} QQ \u4EA4\u6D41\u7FA4</div><div style="font-size:11.5px;opacity:.7;">\u52A0\u5165 QQ \u7FA4\uFF0C\u5B9E\u65F6\u4EA4\u6D41\u53CD\u9988</div>';
      optQQ.addEventListener("click", () => {
        if (modal) modal.style.display = "none";
        openQQGroupModal();
      });
      [optSurvey, optQQ].forEach((b) => {
        b.addEventListener("mouseenter", () => {
          b.style.background = "var(--fnos-ui-pill-hover)!important";
          b.style.borderColor = "var(--fnos-ui-pill-border)";
        });
        b.addEventListener("mouseleave", () => {
          b.style.background = "var(--fnos-ui-input-bg)!important";
          b.style.borderColor = "var(--fnos-ui-border3)";
        });
      });
      card.appendChild(optSurvey);
      card.appendChild(optQQ);
      modal.appendChild(card);
      document.body.appendChild(modal);
    }
    modal.style.display = "flex";
  };
  var openQQGroupModal = () => {
    let modal = document.getElementById("fnos-qq-group-modal");
    if (!modal) {
      modal = document.createElement("div");
      modal.id = "fnos-qq-group-modal";
      modal.setAttribute("data-fnos-ui", "1");
      modal.style.cssText = "position:fixed;z-index:2147483703;inset:0;display:none;align-items:center;justify-content:center;background:rgba(0,0,0,.5);";
      modal.addEventListener("click", (e) => {
        if (e.target === modal) modal.style.display = "none";
      });
      const card = document.createElement("div");
      card.style.cssText = "width:320px;border-radius:18px;padding:22px;color:var(--fnos-ui-text);background:var(--fnos-ui-panel-bg)!important;border:1px solid var(--fnos-ui-border-outer);box-shadow:0 18px 50px rgba(80,60,120,.28),0 4px 16px rgba(80,60,120,.14);backdrop-filter:blur(30px) saturate(150%);-webkit-backdrop-filter:blur(30px) saturate(150%);";
      card.innerHTML = '<div id="fnos-qq-back" style="display:flex;align-items:center;gap:6px;margin-bottom:16px;cursor:pointer;font-size:13px;font-weight:600;color:var(--fnos-ui-pill-text);"><span style="font-size:17px;line-height:1;">\u2190</span><span>\u8FD4\u56DE</span></div><div style="font-size:20px;font-weight:800;color:var(--fnos-ui-pill-text);margin-bottom:6px;">\u{1F4AC} QQ \u4EA4\u6D41\u7FA4</div><div style="font-size:12.5px;line-height:1.7;color:var(--fnos-ui-text);opacity:.82;margin-bottom:18px;">\u70B9\u51FB\u4E0B\u65B9\u6309\u94AE\u52A0\u5165 QQ \u7FA4\uFF0C\u5B9E\u65F6\u4EA4\u6D41\u4F7F\u7528\u4F53\u9A8C\u4E0E\u5EFA\u8BAE\u3002</div><a id="fnos-qq-join" href="' + QQ_GROUP_URL + '" style="display:inline-block;font-size:13px;font-weight:700;color:var(--fnos-ui-pill-text);text-decoration:none;padding:9px 22px;border-radius:10px;background:var(--fnos-ui-pill-bg)!important;border:1px solid var(--fnos-ui-pill-border);transition:background .15s,transform .1s;">\u2795 \u52A0\u5165 QQ \u7FA4</a>';
      modal.appendChild(card);
      document.body.appendChild(modal);
      document.getElementById("fnos-qq-back").addEventListener("click", (e) => {
        e.preventDefault();
        e.stopPropagation();
        modal.style.display = "none";
        const choice = document.getElementById("fnos-feedback-choice-modal");
        if (choice) choice.style.display = "flex";
      });
      document.getElementById("fnos-qq-join").addEventListener("click", async (e) => {
        e.preventDefault();
        e.stopPropagation();
        try {
          await ipcRenderer.invoke("app:open-external", QQ_GROUP_URL);
        } catch (_) {
        }
      });
      const qjoin = document.getElementById("fnos-qq-join");
      qjoin.onmouseenter = () => {
        qjoin.style.transform = "scale(1.03)";
        qjoin.style.background = "var(--fnos-ui-pill-hover)!important";
        qjoin.style.color = "#fff";
      };
      qjoin.onmouseleave = () => {
        qjoin.style.transform = "";
        qjoin.style.background = "var(--fnos-ui-pill-bg)!important";
        qjoin.style.color = "var(--fnos-ui-pill-text)";
      };
    }
    modal.style.display = "flex";
  };

  // src/preload/plugins/embyWall/state.ts
  var S = {
    logEnabled: false,
    detailBoxless: false,
    wheelHScrollEnabled: false,
    perfModeEnabled: false,
    hotSource: "douban",
    carouselLogoEnabled: true,
    apiShows: [],
    apiLoaded: false,
    apiLoading: false,
    carouselInfos: [],
    carouselShows: [],
    carouselBase: "",
    carouselInited: false,
    carouselRevealed: false,
    leftHome: false,
    carouselContainer: null,
    carouselUpdatedAt: 0,
    carouselWrapper: null,
    carouselPosterStrip: null,
    placeholderInited: false,
    carouselProgressEl: null,
    carouselProgressCount: 0,
    carouselProgressTimer: null,
    carouselBarFill: null,
    carouselPctEl: null,
    carouselStatusEl: null,
    carouselProgressPct: 0,
    carouselLoadedButNone: false,
    carouselCleanup: null,
    carouselResume: null,
    diagStuckTicks: 0,
    diagStuckSince: 0,
    diagStuckLogged: false,
    diagLastShows: [],
    refreshThemeSeg: null,
    detailGlassInited: false
  };
  var CAROUSEL_TARGET = 10;
  var CAROUSEL_SCRAPE_CAP = 18;
  function getLogEnabled() {
    return S.logEnabled;
  }
  function setLogEnabled(v) {
    S.logEnabled = v;
  }

  // src/preload/plugins/embyWall/theme.ts
  var UI_THEME_KEY = "fnos-ui-theme";
  function getUiTheme() {
    try {
      const v = localStorage.getItem(UI_THEME_KEY);
      if (v === "light" || v === "dark" || v === "system") return v;
    } catch (e) {
    }
    return "light";
  }
  function systemPrefersDark() {
    try {
      return !!(window.matchMedia && window.matchMedia("(prefers-color-scheme: dark)").matches);
    } catch (e) {
      return false;
    }
  }
  function getEffectiveDark() {
    const m = getUiTheme();
    if (m === "system") return systemPrefersDark();
    return m === "dark";
  }
  function applyThemeToFnos(isDark) {
    const html = document.documentElement;
    html.classList.toggle("dark", isDark);
    html.classList.toggle("light", !isDark);
    html.style.colorScheme = isDark ? "dark" : "light";
    const body = document.body;
    if (body) body.setAttribute("theme-mode", isDark ? "dark" : "light");
    try {
      localStorage.setItem("fnos-theme-mode", isDark ? "dark" : "light");
      localStorage.setItem("os-theme-mode", isDark ? "dark" : "light");
      localStorage.setItem("mc-theme", isDark ? "dark" : "light");
    } catch (e) {
    }
  }
  function applyUiTheme() {
    applyThemeToFnos(getEffectiveDark());
    if (S.refreshThemeSeg) {
      try {
        S.refreshThemeSeg();
      } catch (e) {
      }
    }
  }
  function setUiTheme(mode) {
    try {
      localStorage.setItem(UI_THEME_KEY, mode);
    } catch (e) {
    }
    applyThemeToFnos(getEffectiveDark());
  }
  function injectUiThemeStyle() {
    if (document.getElementById("fnos-ui-theme-style")) return;
    const s = document.createElement("style");
    s.id = "fnos-ui-theme-style";
    s.textContent = `
:root{
  --fnos-ui-panel-bg:linear-gradient(165deg,rgba(250,251,254,.94),rgba(240,243,250,.96));
  /* [lc-1098] \u8BBE\u7F6E\u9762\u677F\u8868\u9762\u5E95(\u4E0E --fnos-ui-panel-bg \u5206\u79BB): \u9ED8\u8BA4\u534A\u900F\u2014\u2014\u4FDD\u7559\u78E8\u7802\u73BB\u7483\u89C2\u611F,
     alpha \u53D6 .78 \u662F\u300C\u7CCA\u58C1\u7EB8\u900F\u51FA hue \u4F46\u4EAE\u5EA6\u88AB\u9489\u4F4F\u300D\u7684\u4E0B\u9650(\u6700\u574F\u6DF1\u8272\u5E95\u4E0A\u6B21\u7EA7\u6587\u5B57\u4ECD \u22654.6:1)\u3002 */
  --fnos-ui-panel-surface:linear-gradient(165deg,rgba(250,251,254,.78),rgba(240,243,250,.80));
  --fnos-ui-text:#2f3550;
  --fnos-ui-sec:#4a6fd4;
  --fnos-ui-muted:#565f7e;
  --fnos-ui-muted2:#737d99;
  /* [lc-1103] \u6B64\u524D\u4ECE\u672A\u5B9A\u4E49: embyWall.ts \u6709 39 \u5904\u72B6\u6001/\u8BF4\u660E\u884C\u5199 color:var(--fnos-ui-sub),
     \u60AC\u7A7A\u53D8\u91CF \u2192 IACVT \u2192 \u6574\u6761 color \u4F5C\u5E9F, \u6B21\u7EA7\u6587\u5B57\u7EE7\u627F\u6B63\u6587\u5168\u4EAE\u8272\u3002\u522B\u540D\u5230 muted, \u6DF1\u8272\u6863\u968F\u4E4B\u6362\u503C\u3002 */
  --fnos-ui-sub:var(--fnos-ui-muted);
  --fnos-ui-btn-text:#3d4a6e;
  --fnos-ui-btn-text2:#5a6480;
  --fnos-ui-border:rgba(90,120,200,.14);
  --fnos-ui-border2:rgba(90,120,200,.12);
  --fnos-ui-border3:rgba(90,120,200,.16);
  --fnos-ui-border-strong:rgba(90,120,200,.22);
  --fnos-ui-border-outer:rgba(140,160,220,.35);
  --fnos-ui-btn-bg:rgba(90,120,200,.12);
  --fnos-ui-btn-bg2:rgba(90,120,200,.10);
  --fnos-ui-btn-hover:rgba(109,127,242,.30);
  --fnos-ui-btn-hover2:rgba(109,127,242,.26);
  --fnos-ui-row-hover:rgba(90,120,200,.08);
  --fnos-ui-input-bg:rgba(255,255,255,.5);
  --fnos-ui-accent:#6d7ff2;
  --fnos-ui-warn:#b06a3a;
  --fnos-ui-ok:#3a8c5a;
  --fnos-ui-pill-bg:rgba(90,110,220,.12);
  --fnos-ui-pill-border:rgba(90,120,220,.30);
  --fnos-ui-pill-hover:rgba(109,127,242,.90);
  --fnos-ui-pill-text:#4a5fd0;
  --fnos-ui-exit-on:rgba(109,127,242,.92);
  --fnos-ui-exit-off:rgba(255,255,255,.55);
  --fnos-hero-container:rgba(244,246,252,.5);
  --fnos-hero-panel:linear-gradient(160deg,rgba(247,249,253,.80),rgba(238,242,250,.86));
  --fnos-hero-dots:rgba(248,250,253,.65);
  --fnos-hero-edge:linear-gradient(90deg,transparent 66%,rgba(242,246,252,.85) 100%);
  --fnos-hero-dot:rgba(0,0,0,.16);
  --fnos-hero-title:#0f1c3f;
  --fnos-hero-title-grad:linear-gradient(120deg,#00d4ff 0%,#4da3ff 22%,#ff5cd0 55%,#ffb347 82%,#ffd166 100%); /* [lc-591] \u70AB\u5F69\u9713\u8679\u6E10\u53D8 */
  --fnos-hero-title-glow:drop-shadow(0 1px 0 rgba(255,255,255,.5)); /* [lc-593] \u53BB\u6389\u5F69\u8272\u9713\u8679\u5149\u6655(\u7528\u6237\u8981\u6C42\u4E0D\u505A\u9634\u5F71), \u4EC5\u6781\u5F31\u767D\u8272\u63CF\u8FB9\u4FDD\u8BC1\u53EF\u8BFB */
  --fnos-hero-desc:rgba(20,35,70,.82);
  --fnos-hero-shadow:0 1px 10px rgba(255,255,255,.5);
  --fnos-hero-divider:linear-gradient(90deg,transparent,rgba(91,140,255,.55),transparent);
  /* \u8F6E\u64AD\u300C\u5F00\u59CB\u89C2\u770B\u300D\u6309\u94AE(\u4E3B\u9898\u81EA\u9002\u5E94, \u9AD8\u5BF9\u6BD4) */
  --fnos-hero-play-bg:rgba(78,102,220,.94);
  --fnos-hero-play-text:#ffffff;
  --fnos-hero-play-border:rgba(78,102,220,.9);
  --fnos-hero-play-hover:rgba(94,120,235,1);
  --fnos-ui-veil:linear-gradient(180deg,rgba(244,246,252,.6) 0%,rgba(238,242,250,.55) 100%);
  --fnos-detail-grad:linear-gradient(180deg,transparent 45%,rgba(12,18,35,.08) 72%,rgba(230,240,255,.22) 100%);
  --fnos-detail-desc:linear-gradient(135deg,rgba(255,255,255,.20),rgba(240,248,255,.25));
  --fnos-detail-desc-border:rgba(255,255,255,.30);
  --fnos-detail-card:linear-gradient(145deg,rgba(255,255,255,.18),rgba(232,244,255,.25));
  --fnos-detail-card-border:rgba(255,255,255,.28);
  --fnos-detail-bar:linear-gradient(180deg,rgba(255,255,255,.15),rgba(240,248,255,.20));
  --fnos-detail-bar-border:rgba(255,255,255,.25);
  --fnos-detail-season-grad:linear-gradient(180deg,transparent 30%,rgba(15,22,40,.18) 58%,rgba(235,243,255,.78) 100%);
  --fnos-detail-season-sec:linear-gradient(135deg,rgba(255,255,255,.55),rgba(240,246,255,.6));
  --fnos-detail-season-sec-border:rgba(255,255,255,.5);
  --fnos-detail-ep:linear-gradient(148deg,rgba(255,255,255,.48),rgba(232,242,255,.58));
  --fnos-detail-ep-border:rgba(255,255,255,.48);
  --fnos-detail-scroll:linear-gradient(180deg,rgba(238,244,255,.3),rgba(248,250,255.35));
  --fnos-sidebar-bg:linear-gradient(160deg,rgba(248,250,253,.60),rgba(240,244,250,.64));
  --fnos-sidebar-border:1px solid rgba(255,255,255,.5);
  --fnos-sidebar-shadow:inset 1px 0 0 rgba(255,255,255,.5),-8px 0 32px rgba(120,130,160,.08);
  --fnos-hero-panel-border:1px solid rgba(255,255,255,.5);
  --fnos-detail-shadow-1:0 3px 16px rgba(31,41,90,.04),0 1px 0 rgba(255,255,255,.5);
  --fnos-detail-shadow-2:0 4px 20px rgba(31,41,90,.06),0 1px 0 rgba(255,255,255,.7),inset 0 1px 0 rgba(255,255,255,.5);
  --fnos-detail-shadow-3:0 14px 40px rgba(91,140,255,.14),0 1px 0 rgba(255,255,255,.7),inset 0 1px 0 rgba(255,255,255,.5);
  --fnos-exit-border-on:1px solid rgba(109,127,242,.6);
  --fnos-exit-border-off:1px solid rgba(90,120,200,.18);
  --fnos-skel-bg:rgba(255,255,255,.45);
  --fnos-skel-shine:rgba(255,255,255,.8);
  --fnos-sidebar-btn-bg:rgba(52,64,100,.24);
  /* [lc-1099] \u62BD\u5C49\u9762\u677F/\u906E\u7F69\u7684 backdrop-filter \u503C\u8D70\u53D8\u91CF: applySidebarGlass \u5199\u7684\u662F inline !important,
     \u6837\u5F0F\u8868\u95F8\u538B\u4E0D\u4F4F, \u6027\u80FD\u6A21\u5F0F\u9760 html.fnos-perf \u628A\u53D8\u91CF\u89E3\u6790\u6210 none \u5728\u8BA1\u7B97\u671F\u5173\u6389 */
  --fnos-sb-bf:blur(56px) saturate(135%) brightness(1.02);
  --fnos-drawer-bf:blur(8px) saturate(120%);
  --fnos-qr-bg:#fff;
  --fnos-modal-overlay:rgba(30,34,58,.42);
  --fnos-modal-inner-shadow:inset 0 1px 0 rgba(255,255,255,.6);
  --fnos-titlebar-icon:#444;
  --fnos-titlebar-hover-minmax:rgba(0,0,0,.05);
  --fnos-titlebar-hover-close-bg:rgba(232,17,35,.10);
  --fnos-titlebar-hover-close-icon:#e81123;
}
html.dark{
  --fnos-ui-panel-bg:linear-gradient(165deg,rgba(30,33,48,.94),rgba(24,27,40,.96));
  --fnos-ui-panel-surface:linear-gradient(165deg,rgba(30,33,48,.78),rgba(24,27,40,.80));
  --fnos-ui-text:#e5e9f7;
  --fnos-ui-sec:#8fa8f0;
  --fnos-ui-muted:#a9b2d0;
  --fnos-ui-muted2:#8e97b8;
  --fnos-ui-btn-text:#c9d2ee;
  --fnos-ui-btn-text2:#a9b2d0;
  --fnos-ui-border:rgba(140,160,220,.18);
  --fnos-ui-border2:rgba(140,160,220,.14);
  --fnos-ui-border3:rgba(140,160,220,.20);
  --fnos-ui-border-strong:rgba(140,160,220,.28);
  --fnos-ui-border-outer:rgba(150,170,230,.42);
  --fnos-ui-btn-bg:rgba(109,127,242,.20);
  --fnos-ui-btn-bg2:rgba(109,127,242,.16);
  --fnos-ui-btn-hover:rgba(125,143,255,.40);
  --fnos-ui-btn-hover2:rgba(125,143,255,.34);
  --fnos-ui-row-hover:rgba(109,127,242,.14);
  --fnos-ui-input-bg:rgba(52,58,84,.30);
  --fnos-ui-accent:#93a5ff;
  --fnos-ui-warn:#e3a06a;
  --fnos-ui-ok:#6fcf8e;
  --fnos-ui-pill-bg:rgba(109,127,242,.24);
  --fnos-ui-pill-border:rgba(150,170,230,.34);
  --fnos-ui-pill-hover:rgba(120,138,250,.95);
  --fnos-ui-pill-text:#b9c6ff;
  --fnos-ui-exit-on:rgba(116,134,248,.95);
  --fnos-ui-exit-off:rgba(52,58,84,.30);
  --fnos-hero-container:rgba(36,40,58,.55);
  --fnos-hero-panel:linear-gradient(160deg,rgba(36,40,58,.82),rgba(28,32,46,.88));
  --fnos-hero-dots:rgba(62,68,94,.72);
  --fnos-hero-edge:linear-gradient(90deg,transparent 66%,rgba(58,64,90,.92) 100%);
  --fnos-hero-dot:rgba(200,206,228,.35);
  --fnos-hero-title:#f0f2ff;
  --fnos-hero-title-grad:linear-gradient(120deg,#00e5ff 0%,#4da3ff 22%,#ff5cd0 55%,#ffb347 82%,#ffd166 100%); /* [lc-591] \u70AB\u5F69\u9713\u8679\u6E10\u53D8 */
  --fnos-hero-title-glow:drop-shadow(0 1px 2px rgba(0,0,0,.35)); /* [lc-593] \u53BB\u6389\u5F69\u8272\u9713\u8679\u5149\u6655(\u7528\u6237\u8981\u6C42\u4E0D\u505A\u9634\u5F71), \u4EC5\u6781\u5F31\u6DF1\u8272\u8FD1\u5F71\u4FDD\u8BC1\u53EF\u8BFB */
  --fnos-hero-desc:rgba(224,229,248,.88);
  --fnos-hero-shadow:0 1px 10px rgba(0,0,0,.5);
  --fnos-hero-divider:linear-gradient(90deg,transparent,rgba(140,160,255,.6),transparent);
  /* \u8F6E\u64AD\u300C\u5F00\u59CB\u89C2\u770B\u300D\u6309\u94AE(\u4E3B\u9898\u81EA\u9002\u5E94, \u9AD8\u5BF9\u6BD4) */
  --fnos-hero-play-bg:rgba(88,108,245,.95);
  --fnos-hero-play-text:#ffffff;
  --fnos-hero-play-border:rgba(140,155,255,.7);
  --fnos-hero-play-hover:rgba(105,124,252,1);
  --fnos-ui-veil:linear-gradient(180deg,rgba(28,32,46,.6) 0%,rgba(22,26,38,.55) 100%);
  --fnos-detail-grad:linear-gradient(180deg,transparent 45%,rgba(0,0,0,.30) 72%,rgba(18,14,30,.58) 100%);
  --fnos-detail-desc:linear-gradient(135deg,rgba(50,40,72,.45),rgba(34,27,52,.55));
  --fnos-detail-desc-border:rgba(255,255,255,.12);
  --fnos-detail-card:linear-gradient(145deg,rgba(54,44,76,.42),rgba(38,30,56,.52));
  --fnos-detail-card-border:rgba(255,255,255,.10);
  --fnos-detail-bar:linear-gradient(180deg,rgba(48,38,68,.20),rgba(33,26,50,.26));
  --fnos-detail-bar-border:rgba(255,255,255,.10);
  --fnos-detail-season-grad:linear-gradient(180deg,transparent 30%,rgba(0,0,0,.40) 58%,rgba(18,14,30,.72) 100%);
  --fnos-detail-season-sec:linear-gradient(135deg,rgba(60,50,84,.18),rgba(45,36,64,.22));
  --fnos-detail-season-sec-border:rgba(255,255,255,.12);
  --fnos-detail-ep:linear-gradient(148deg,rgba(58,48,82,.40),rgba(40,32,58,.50));
  --fnos-detail-ep-border:rgba(255,255,255,.12);
  --fnos-detail-scroll:linear-gradient(180deg,rgba(20,16,34,.45),rgba(24,18,38,.50));
  --fnos-sidebar-bg:linear-gradient(160deg,rgba(36,40,58,.82),rgba(28,32,46,.88));
  --fnos-sidebar-border:1px solid rgba(255,255,255,.08);
  --fnos-sidebar-shadow:inset 1px 0 0 rgba(255,255,255,.06),-8px 0 32px rgba(0,0,0,.30);
  --fnos-hero-panel-border:1px solid rgba(255,255,255,.10);
  --fnos-detail-shadow-1:0 3px 16px rgba(0,0,0,.25),0 1px 0 rgba(255,255,255,.06);
  --fnos-detail-shadow-2:0 4px 20px rgba(0,0,0,.30),0 1px 0 rgba(255,255,255,.10),inset 0 1px 0 rgba(255,255,255,.06);
  --fnos-detail-shadow-3:0 14px 40px rgba(91,140,255,.18),0 1px 0 rgba(255,255,255,.10),inset 0 1px 0 rgba(255,255,255,.06);
  --fnos-exit-border-on:1px solid rgba(150,170,230,.6);
  --fnos-exit-border-off:1px solid rgba(140,160,220,.18);
  --fnos-skel-bg:rgba(160,168,190,.18);
  --fnos-skel-shine:rgba(200,208,228,.18);
  --fnos-sidebar-btn-bg:rgba(30,34,52,.38);
  --fnos-qr-bg:rgba(220,226,240,.95);
  --fnos-modal-overlay:rgba(0,0,0,.60);
  --fnos-modal-inner-shadow:inset 0 1px 0 rgba(255,255,255,.10);
  --fnos-titlebar-icon:#c2cbee;
  --fnos-titlebar-hover-minmax:rgba(255,255,255,.08);
  --fnos-titlebar-hover-close-bg:rgba(232,17,35,.18);
  --fnos-titlebar-hover-close-icon:#ff4d5a;
}
/* [lc-1098\u2192lc-1099] \u6027\u80FD\u6A21\u5F0F\u5B9E\u5E95\u5957: \u534A\u900F\u5E95\u5728\u5173\u78E8\u7802\u540E\u4F1A\u9732\u6E05\u6670\u58C1\u7EB8/\u7CCA\u5E95, \u7528\u6237\u8981\u6C42 perf \u76F4\u63A5\u5B9E\u5FC3\u5E95\u8272\u3002
   \u8272\u76F8\u7167\u6284 :root/html.dark \u73B0\u503C\u3001alpha\u21921; \u7F6E\u4E8E html.dark \u4E4B\u540E\u9760\u987A\u5E8F\u53D6\u80DC\u3002
   [lc-1099] --fnos-ui-panel-surface \u662F**\u552F\u4E00**\u7ECF background-image \u6D88\u8D39\u7684\u53D8\u91CF(embyWall.ts:1273
   \u4F5C\u4E3A sheen \u5149\u6CFD\u4E0B\u7684\u7B2C\u4E8C\u5C42), \u7EAF\u8272\u5728 background-image \u91CC\u975E\u6CD5(IACVT)\u4F1A\u6574\u6761\u58F0\u660E\u4F5C\u5E9F\u2192\u9762\u677F\u5168\u900F,
   \u6545\u5B83\u5FC5\u987B\u4FDD\u6301**\u4E0D\u900F\u660E\u6E10\u53D8**; \u5176\u4F59\u53D8\u91CF\u8D70 background \u7B80\u5199, \u7EAF\u8272\u5408\u6CD5, \u5E73\u4E3A\u7EAF\u8272\u65E0\u59A8\u3002 */
html.fnos-perf{
  --fnos-ui-panel-surface:linear-gradient(165deg,#fafbfe,#f0f3fa);
  --fnos-ui-panel-bg:#fafbfe;
  --fnos-ui-input-bg:#ffffff;
  --fnos-hero-container:#f4f6fc;
  --fnos-hero-panel:#f7f9fd;
  --fnos-hero-dots:#f8fafd;
  --fnos-ui-veil:#f4f6fc;
  --fnos-sidebar-bg:#f8fafd;
  --fnos-sidebar-btn-bg:#c3c9d8;
  --fnos-skel-bg:#eceff5;
  --fnos-sb-bf:none;
  --fnos-drawer-bf:none;
}
html.fnos-perf.dark{
  --fnos-ui-panel-surface:linear-gradient(165deg,#1e2130,#181b28);
  --fnos-ui-panel-bg:#1e2130;
  --fnos-ui-input-bg:#343a54;
  --fnos-hero-container:#24283a;
  --fnos-hero-panel:#24283a;
  --fnos-hero-dots:#3e445e;
  --fnos-ui-veil:#1c202e;
  --fnos-sidebar-bg:#24283a;
  --fnos-sidebar-btn-bg:#2e3348;
  --fnos-skel-bg:#3a3f52;
}
/* [lc-1103] \u9762\u677F\u4F5C\u7528\u57DF\u5FC5\u987B\u518D\u58F0\u660E\u4E00\u6B21: \u81EA\u5B9A\u4E49\u5C5E\u6027\u503C\u91CC\u7684 var() \u5728**\u58F0\u660E\u8BE5\u5C5E\u6027\u7684\u5143\u7D20**\u4E0A\u89E3\u6790,
   :root \u90A3\u6761\u62FF\u5230\u7684\u662F html \u7684 muted, \u5403\u4E0D\u5230 lc-1098 \u6309\u534A\u900F/\u4E0D\u900F\u660E\u4E24\u6863\u5728\u9762\u677F\u4E0A\u91CD\u5B9A\u4E49\u7684 muted\u3002 */
#fnos-settings-panel{--fnos-ui-sub:var(--fnos-ui-muted)}`;
    (document.head || document.documentElement).appendChild(s);
  }
  function removeThemeModeSetting() {
    var _a;
    const candidates = document.querySelectorAll("strong, p");
    const title = Array.from(candidates).find((el) => (el.textContent || "").trim() === "\u4E3B\u9898\u6A21\u5F0F");
    if (!title) return;
    let block = title;
    while (block && block.parentElement) {
      if (((_a = block.classList) == null ? void 0 : _a.contains("flex")) && block.classList.contains("flex-col") && block.classList.contains("gap-4")) {
        block.style.setProperty("display", "none", "important");
        return;
      }
      block = block.parentElement;
    }
  }

  // src/preload/plugins/embyWall/log.ts
  init_electron();
  var LOG_TAG = "[EmbyWall]";
  function applyEmbyWallDebugFilter(payload) {
    const enabled = !!(payload == null ? void 0 : payload.enabled);
    const comps = (payload == null ? void 0 : payload.components) || {};
    setLogEnabled(enabled && comps["embywall"] !== false);
  }
  ipcRenderer.on("debug-filter", (_e, payload) => applyEmbyWallDebugFilter(payload));
  try {
    ipcRenderer.send("debug-filter-request");
  } catch (e) {
  }
  function emitLog(msg) {
    try {
      ipcRenderer.invoke("log-message", "info", msg);
    } catch (e) {
    }
    try {
      console.log(msg);
    } catch (e) {
    }
  }
  function log(...a) {
    if (!getLogEnabled()) return;
    emitLog(LOG_TAG + " " + a.join(" "));
  }
  function isSeasonLayoutDebugOn() {
    try {
      return localStorage.getItem("fntvSeasonLayoutDebug") !== "0";
    } catch (e) {
      return true;
    }
  }
  function dlog(...a) {
    if (!isSeasonLayoutDebugOn()) return;
    emitLog(LOG_TAG + "[LAYOUT] " + a.join(" "));
  }
  function isCarouselDebugOn() {
    try {
      return localStorage.getItem("fntvCarouselDebug") !== "0";
    } catch (e) {
      return true;
    }
  }
  function clog(...a) {
    if (!isCarouselDebugOn()) return;
    emitLog(LOG_TAG + "[CAROUSEL] " + a.join(" "));
  }

  // src/preload/plugins/embyWall/carousel/images.ts
  async function fetchImageAuth(fullUrl, opts) {
    var _a;
    const label = (opts == null ? void 0 : opts.label) || "img";
    const isStrm = !!(opts == null ? void 0 : opts.isStrm);
    const timeoutMs = (_a = opts == null ? void 0 : opts.timeoutMs) != null ? _a : isStrm ? 8e3 : 15e3;
    if (!fullUrl) {
      if (isStrm) log("[DIAG] fetchImg \u8DF3\u8FC7(\u7A7AURL) label=", label, "isStrm=true");
      return null;
    }
    const first = await fetchImageOnce(fullUrl, timeoutMs, label, isStrm);
    if (first || !isStrm) return first;
    log("[DIAG] fetchImg STRm \u9996\u6B21\u5931\u8D25, \u91CD\u8BD5 1 \u6B21 label=", label);
    return await fetchImageOnce(fullUrl, Math.min(timeoutMs, 6e3), label, isStrm);
  }
  async function fetchImageOnce(fullUrl, timeoutMs, label, isStrm) {
    const t0 = Date.now();
    const controller = new AbortController();
    const to = window.setTimeout(() => controller.abort(), timeoutMs);
    try {
      const { ipcRenderer: ipcRenderer2 } = (init_electron(), __toCommonJS(electron_exports));
      let path = fullUrl;
      const m = fullUrl.match(/^https?:\/\/[^/]+(\/.*)$/);
      if (m) path = m[1];
      const crossOrigin = m ? new URL(fullUrl).origin !== location.origin : false;
      const authx = await ipcRenderer2.invoke("fnos-gen-authx", path);
      const resp = await fetch(fullUrl, { credentials: "include", headers: { "Authx": authx }, signal: controller.signal });
      const ct = resp.headers.get("content-type") || "";
      const ms = Date.now() - t0;
      if (!resp.ok || !ct.startsWith("image/")) {
        log("[DIAG] fetchImg \u5931\u8D25", label, "status", resp.status, "ct", ct.substring(0, 24), "isStrm", isStrm, "ms", ms, "path", path.substring(0, 50));
        try {
          const t2 = await resp.text();
          log("[DIAG] fetchImg \u975E\u56FE\u7247/\u5931\u8D25 body:", t2.substring(0, 120));
        } catch (e) {
        }
        return null;
      }
      const blob = await resp.blob();
      return URL.createObjectURL(blob);
    } catch (e) {
      const ms = Date.now() - t0;
      if (e && e.name === "AbortError") log("[DIAG] fetchImg \u8D85\u65F6(\u88AB abort) label=", label, "isStrm", isStrm, "timeoutMs", timeoutMs, "ms", ms);
      else log("[DIAG]  fetchImg err", label, "isStrm", isStrm, "ms", ms, String(e).substring(0, 120));
      return null;
    } finally {
      clearTimeout(to);
    }
  }
  async function resolveShowBackdrop(show, base) {
    let pic = "";
    if (show && show.backdrop) {
      if (show.backdrop.startsWith("http") || show.backdrop.startsWith("/v/api/")) pic = show.backdrop;
      else pic = `${base}/v/api/v1/${show.backdrop}`;
    }
    if (!pic) return null;
    const b = await fetchImageAuth(pic, { label: "pick:" + (show.title || "").substring(0, 10), isStrm: !!show.strmTag, timeoutMs: 8e3 });
    if (!b) return null;
    const ok = await new Promise((resolve) => {
      const im = new Image();
      const imTo = window.setTimeout(() => resolve(false), 6e3);
      im.onload = () => {
        clearTimeout(imTo);
        const w = im.naturalWidth || 0, h = im.naturalHeight || 0;
        resolve(w > 0 && h > 0 && w >= h);
      };
      im.onerror = () => {
        clearTimeout(imTo);
        resolve(false);
      };
      im.src = b;
    });
    if (!ok) {
      try {
        URL.revokeObjectURL(b);
      } catch {
      }
      return null;
    }
    const dataUrl = await blobToDataURL(b);
    try {
      URL.revokeObjectURL(b);
    } catch {
    }
    return dataUrl;
  }
  async function blobToDataURL(blobUrl) {
    try {
      const resp = await fetch(blobUrl);
      const blob = await resp.blob();
      return await new Promise((resolve, reject) => {
        const reader = new FileReader();
        reader.onloadend = () => resolve(reader.result);
        reader.onerror = () => reject(reader.error);
        reader.readAsDataURL(blob);
      });
    } catch (e) {
      return blobUrl;
    }
  }
  function applyCarouselBackdrop(show, target, base) {
    const dataUrl = show && show._backdropBlob;
    const title = (show && show.title || "").substring(0, 10);
    if (dataUrl) {
      target.style.backgroundImage = `url("${dataUrl}")`;
      return;
    }
    if (show && show._backdropIsPortrait) return;
    startFetchFallback(show, target, base, title);
  }
  function startFetchFallback(show, target, base, title) {
    const p = show && show.backdrop || "";
    if (!p) return;
    const pic = p.startsWith("http") || p.startsWith("/v/api/") ? p : `${base}/v/api/v1/${p}`;
    fetchImageAuth(pic, { label: "cb:" + title, isStrm: !!(show && show.strmTag) }).then(async (b) => {
      if (!b) return;
      const dataUrl = await blobToDataURL(b);
      try {
        URL.revokeObjectURL(b);
      } catch {
      }
      const im = new Image();
      const to = window.setTimeout(() => {
        target.style.backgroundImage = `url("${dataUrl}")`;
      }, 4e3);
      im.onload = () => {
        clearTimeout(to);
        const w = im.naturalWidth || 0, h = im.naturalHeight || 0;
        if (w > 0 && h > 0 && w < h) return;
        target.style.backgroundImage = `url("${dataUrl}")`;
      };
      im.onerror = () => {
        clearTimeout(to);
      };
      im.src = dataUrl;
    });
  }
  function detectStrmOrCloud(d) {
    if (!d || typeof d !== "object") return "";
    const hay = [];
    for (const k of ["path", "file_path", "filepath", "Path", "FilePath", "media_path", "source", "type", "media_type", "library_type", "strm", "is_strm", "protocol"]) {
      const v = d[k];
      if (typeof v === "string") hay.push(v);
    }
    const arr = d.media_sources || d.mediaSources || d.media_stream || d.MediaSources || d.streams || d.play_info || d.sources || [];
    if (Array.isArray(arr)) {
      for (const it of arr) {
        if (!it) continue;
        if (typeof it === "string") hay.push(it);
        else if (typeof it === "object") {
          for (const kk of ["path", "file_path", "url", "src", "download_url", "DownloadURL", "Path", "Url", "protocol"]) {
            const v = it[kk];
            if (typeof v === "string") hay.push(v);
          }
        }
      }
    }
    const joined = hay.join(" ");
    const tags = [];
    if (/\.strm(\?|$|#)/i.test(joined)) tags.push("STRM");
    if (/webdav|web-dav/i.test(joined)) tags.push("WEBDAV");
    if (/cloudstor|cloud_storage|cloudstorage|115|aliyun|quark|uc\.|pan\./i.test(joined)) tags.push("CLOUD");
    if (/^https?:\/\//i.test(joined) && !/(sys\/img|fnos|fntv|\/v\/api)/i.test(joined)) tags.push("REMOTE");
    return tags.join("+");
  }
  async function fetchItemDetail(base, id) {
    try {
      const { ipcRenderer: ipcRenderer2 } = (init_electron(), __toCommonJS(electron_exports));
      const path = `/v/api/v1/item/${id}`;
      const authx = await ipcRenderer2.invoke("fnos-gen-authx", path);
      const ctrl = new AbortController();
      const timer2 = setTimeout(() => ctrl.abort(), 4e3);
      let resp;
      try {
        resp = await fetch(`${base}${path}`, { credentials: "include", headers: { "Authx": authx }, signal: ctrl.signal });
      } finally {
        clearTimeout(timer2);
      }
      if (!resp.ok) return null;
      const json = await resp.json();
      const d = json && json.data || {};
      const strmTag = detectStrmOrCloud(d);
      if (strmTag) log("[DIAG] item", id, "\u7591\u4F3C\u6765\u6E90:", strmTag, "| \u5019\u9009\u8DEF\u5F84=", String(d.path || d.file_path || "").substring(0, 90));
      const pickImg2 = (v, preferLargest = false) => {
        let s = "";
        const extract = (it) => {
          if (typeof it === "string") return it;
          if (!it || typeof it !== "object") return "";
          return it.file_path || it.url || it.path || it.image || it.src || "";
        };
        if (typeof v === "string") s = v;
        else if (Array.isArray(v) && v.length) {
          let best = v[0];
          if (preferLargest) {
            let bestSize = 0;
            for (const it of v) {
              const w = it && (it.width || it.w) || 0;
              const h = it && (it.height || it.h) || 0;
              const sz = w * h;
              if (sz > bestSize) {
                bestSize = sz;
                best = it;
              }
            }
          }
          s = extract(best);
        }
        if (!s) return "";
        if (s.startsWith("http") || s.includes("sys/img")) return s;
        return "sys/img" + (s.startsWith("/") ? s : "/" + s);
      };
      const rel = pickImg2(d.backdrops, true);
      const backdrop = rel ? rel.startsWith("http") ? rel : base + "/v/api/v1/" + rel : "";
      const relPoster = pickImg2(d.posters, true);
      const poster = relPoster ? relPoster.startsWith("http") ? relPoster : base + "/v/api/v1/" + relPoster : "";
      const relLogo = pickImg2(d.logos);
      const logo = relLogo ? relLogo.startsWith("http") ? relLogo : base + "/v/api/v1/" + relLogo : "";
      const totalEps = Number(d.number_of_episodes) || 0;
      const localEps = Number(d.local_number_of_episodes) || 0;
      const totalSeasons = Number(d.number_of_seasons) || 0;
      const localSeasons = Number(d.local_number_of_seasons) || 0;
      const rawYear = Number(d.production_year) || Number(String(d.premiere_date || d.air_date || "").slice(0, 4)) || 0;
      const rawRating = parseFloat(String(d.vote_average || "").trim());
      const rating = isNaN(rawRating) ? 0 : rawRating;
      const statusRaw = (d.status || "").trim();
      let statusText = "";
      if (statusRaw) {
        const s = statusRaw.toLowerCase();
        if (s.includes("continu") || s.includes("\u66F4\u65B0") || s.includes("\u8FDE\u8F7D")) statusText = "\u8FDE\u8F7D\u4E2D";
        else if (s.includes("end") || s.includes("\u5B8C\u7ED3")) statusText = "\u5DF2\u5B8C\u7ED3";
        else if (s.includes("releas") || s.includes("\u4E0A\u6620") || s.includes("\u53D1\u884C")) statusText = "\u5DF2\u4E0A\u6620";
        else statusText = statusRaw;
      }
      let genres = [];
      const g = d.genres || d.genre || d.types || d.categories || d.tags;
      if (Array.isArray(g)) genres = g.map((x) => typeof x === "string" ? x : (x == null ? void 0 : x.name) || (x == null ? void 0 : x.Name) || (x == null ? void 0 : x.title) || "").filter(Boolean);
      else if (typeof g === "string" && g.trim()) genres = g.split(/[,，/、|]/).map((s) => s.trim()).filter(Boolean);
      log("[lc-572] item genres:", JSON.stringify(genres), "(raw=", JSON.stringify(g).substring(0, 100), ")");
      return {
        backdrop,
        poster,
        logo,
        // [lc-606] poster = 竖版(item API data.posters, 右侧海报条用)
        totalEps,
        localEps,
        totalSeasons,
        localSeasons,
        year: rawYear,
        rating,
        statusText,
        genres,
        desc: (d.overview || "").trim(),
        title: (d.title || d.name || "").trim(),
        strmTag
        // [DIAG] 携带来源标签，供轮播渲染/看门狗诊断
      };
    } catch (e) {
      return null;
    }
  }
  function scrapeLandscapeBackdrops() {
    const map = /* @__PURE__ */ new Map();
    try {
      const base = location.origin;
      const links = document.querySelectorAll('a[href*="/v/tv/"],a[href*="/v/movie/"]');
      for (const a of Array.from(links)) {
        const href = a.getAttribute("href") || "";
        const m = href.match(/\/v\/(tv|movie)\/([a-f0-9]{32})/);
        if (!m || map.has(m[2])) continue;
        const img = a.querySelector("img");
        if (!img) continue;
        const nw = img.naturalWidth || 0, nh = img.naturalHeight || 0;
        if (!(nw > 0 && nh > 0 && nw > nh * 1.3)) continue;
        const s = img.currentSrc || img.src || img.getAttribute("src") || "";
        if (s && (s.includes("/sys/img/") || s.startsWith("http"))) {
          map.set(m[2], s.startsWith("/") ? base + s : s);
        }
      }
    } catch (e) {
    }
    return map;
  }

  // src/preload/plugins/embyWall/detail/glass.ts
  var DETAIL_HERO_SEL = ':is(.semi-always-dark[class*="h-[470px]"],.semi-always-dark[class*="min-h-[390px]"],.trim-mc__details--key-version)';
  var ACTIVE_VIEW_SEL = ".trim-ui__cache-outlet--exclude";
  function isDetailPage() {
    const _href = location.href.split(/[?#]/)[0];
    return /\/v\/(tv|movie)\/[a-f0-9]{32}($|\/)/.test(_href) || /\/v\/(tv|movie)\/season\/[a-f0-9]{32}/.test(_href);
  }
  function findActiveDetailView() {
    const views = document.querySelectorAll(ACTIVE_VIEW_SEL);
    for (let i = views.length - 1; i >= 0; i--) {
      const v = views[i];
      if (v.offsetParent !== null && v.querySelector(DETAIL_HERO_SEL)) return v;
    }
    return null;
  }
  function findDetailHero(view) {
    return view.querySelector(DETAIL_HERO_SEL);
  }
  function findHeroBackdropImg(hero) {
    const img = hero.querySelector("img.size-full");
    if (img && (img.currentSrc || img.src)) return img;
    const imgs = Array.from(hero.querySelectorAll("img")).filter((im) => im.currentSrc || im.src).sort((a, b) => (b.offsetHeight || 0) - (a.offsetHeight || 0));
    return imgs[0] || null;
  }

  // src/preload/plugins/hotUpdates.ts
  init_electron();

  // src/preload/core/hooks.ts
  var HookType = /* @__PURE__ */ ((HookType2) => {
    HookType2["OnReady"] = "onReady";
    HookType2["OnDomChange"] = "onDomChange";
    return HookType2;
  })(HookType || {});
  var hooks = Object.values(HookType).reduce((acc, hookType) => {
    acc[hookType] = [];
    return acc;
  }, {});
  function registerHook(type, fn) {
    if (!hooks[type]) {
      throw new Error(`Unknown hook type: ${type}`);
    }
    hooks[type].push(fn);
  }
  function runHooks(type, ...args) {
    if (!hooks[type]) return;
    hooks[type].forEach((fn) => fn(...args));
  }

  // src/preload/core/pageMode.ts
  function isFntvTvPage() {
    const p = location.pathname || "";
    return p === "/v" || p.startsWith("/v/");
  }

  // src/preload/core/logger.ts
  init_electron();
  var preloadLogger = {
    debug: (...args) => {
      try {
        ipcRenderer.invoke("log-message", "debug", ...args);
      } catch (error) {
        if (false) {
          console.debug(...args);
        }
      }
    },
    info: (...args) => {
      try {
        ipcRenderer.invoke("log-message", "info", ...args);
      } catch (error) {
        if (false) {
          console.info(...args);
        }
      }
    },
    warn: (...args) => {
      try {
        ipcRenderer.invoke("log-message", "warn", ...args);
      } catch (error) {
        if (false) {
          console.warn(...args);
        }
      }
    },
    error: (...args) => {
      try {
        ipcRenderer.invoke("log-message", "error", ...args);
      } catch (error) {
        if (false) {
          console.error(...args);
        }
      }
    },
    log: (...args) => {
      try {
        ipcRenderer.invoke("log-message", "info", ...args);
      } catch (error) {
        if (false) {
          console.log(...args);
        }
      }
    },
    // 方便的方法别名
    d: (...args) => preloadLogger.debug(...args),
    // debug简写
    i: (...args) => preloadLogger.info(...args),
    // info简写
    w: (...args) => preloadLogger.warn(...args),
    // warn简写
    e: (...args) => preloadLogger.error(...args)
    // error简写
  };
  var logger_default = preloadLogger;

  // src/preload/plugins/embyWall/carousel/itemListApi.ts
  init_electron();
  var ITEM_LIST_PATH = "/v/api/v1/item/list";
  var LIB_PAGE_SIZE = 1e3;
  var LIB_MAX_PAGES = 10;
  function itemListBody(page, pageSize) {
    return {
      tags: { type: ["Movie", "TV"] },
      // 白名单: 只要已识别的电影/剧集
      sort_type: "DESC",
      sort_column: "create_time",
      // 与 /v/list/all 默认「最近更新」同序(实测首项一致)
      exclude_grouped_video: 1,
      page,
      page_size: pageSize
    };
  }
  async function postItemList(base, body, timeoutMs) {
    const authx = await ipcRenderer.invoke("fnos-gen-authx", ITEM_LIST_PATH, body).catch(() => "");
    const headers = { "Content-Type": "application/json" };
    if (authx) headers.Authx = String(authx);
    const ctrl = new AbortController();
    const timer2 = setTimeout(() => ctrl.abort(), timeoutMs);
    try {
      const resp = await fetch(base + ITEM_LIST_PATH, {
        method: "POST",
        credentials: "include",
        signal: ctrl.signal,
        headers,
        body: JSON.stringify(body)
      });
      const json = await resp.json().catch(() => null);
      if (!json || json.code !== 0 || !json.data || !Array.isArray(json.data.list)) {
        clog("[lc-1083] item/list \u65E0\u6709\u6548\u54CD\u5E94 code=", json && json.code, json && (json.message || json.msg) || "");
        return null;
      }
      return json;
    } finally {
      clearTimeout(timer2);
    }
  }
  function posterUrl(base, rawPoster) {
    const p = String(rawPoster || "");
    return p ? base + "/v/api/v1/sys/img" + (p.startsWith("/") ? p : "/" + p) : "";
  }
  function mediaTypeOf(it) {
    return String(it && it.type || "").toLowerCase() === "movie" ? "movie" : "tv";
  }
  async function fetchRecognizedShows(base, cap = CAROUSEL_SCRAPE_CAP, timeoutMs = 6e3) {
    try {
      const json = await postItemList(base, itemListBody(1, cap * 2), timeoutMs);
      if (!json) {
        clog("[lc-1083] item/list \u65E0\u6709\u6548\u54CD\u5E94 \u2192 \u964D\u7EA7 DOM \u6293\u53D6");
        return [];
      }
      const raw = json.data.list;
      const ordered = raw.filter((it) => it && it.poster).concat(raw.filter((it) => it && !it.poster));
      const shows = ordered.slice(0, cap).map((it) => {
        const rawRating = parseFloat(String(it.vote_average || "").trim());
        return {
          id: String(it.guid || ""),
          title: String(it.title || "").trim(),
          poster: posterUrl(base, it.poster),
          backdrop: "",
          // 横版大图仍由 fetchItemDetail(data.backdrops) 补
          desc: String(it.overview || "").trim(),
          mediaType: mediaTypeOf(it),
          tmdbId: 0,
          totalEps: Number(it.number_of_episodes) || 0,
          localEps: Number(it.local_number_of_episodes) || 0,
          totalSeasons: Number(it.number_of_seasons) || 0,
          localSeasons: Number(it.local_number_of_seasons) || 0,
          year: Number(String(it.release_date || it.air_date || "").slice(0, 4)) || 0,
          rating: isNaN(rawRating) ? 0 : rawRating,
          statusText: "",
          // 由 fetchItemDetail 归一化(连载中/已完结)
          genres: []
        };
      }).filter((s) => s.id && s.title);
      clog("[lc-1083] item/list \u5DF2\u8BC6\u522B\u4F5C\u54C1", shows.length, "/", raw.length, "(total=", json.data.total, ") \u987A\u5E8F:", shows.map((s) => s.title.substring(0, 8)).join(" \u2192 "));
      return shows;
    } catch (e) {
      clog("[lc-1083] item/list \u5F02\u5E38 \u2192 \u964D\u7EA7 DOM \u6293\u53D6:", String(e && e.message || e).substring(0, 120));
      return [];
    }
  }
  async function fetchLibraryItems(base, timeoutMs = 8e3) {
    const out = [];
    const seen = /* @__PURE__ */ new Set();
    let pages = 0;
    try {
      for (let page = 1; page <= LIB_MAX_PAGES; page++) {
        const json = await postItemList(base, itemListBody(page, LIB_PAGE_SIZE), timeoutMs);
        if (!json) break;
        pages = page;
        const list = json.data.list;
        if (!list.length) break;
        for (const it of list) {
          const guid = String(it && it.guid || "");
          const title = String(it && it.title || "").trim();
          if (!guid || !title || seen.has(guid)) continue;
          seen.add(guid);
          const mediaType = mediaTypeOf(it);
          out.push({ title, href: base + "/v/" + mediaType + "/" + guid, mediaType, poster: posterUrl(base, it.poster) });
        }
        if (list.length < LIB_PAGE_SIZE) break;
      }
      clog("[lc-1087] item/list \u5E93\u7D22\u5F15", out.length, "\u9879 (pages=" + pages + ")");
      return out;
    } catch (e) {
      clog("[lc-1087] item/list \u5E93\u7D22\u5F15\u5F02\u5E38(\u5DF2\u6536 " + out.length + " \u9879):", String(e && e.message || e).substring(0, 120));
      return out;
    }
  }

  // src/preload/plugins/hotUpdates.ts
  var PANEL_ID = "fntv-hot-updates";
  var STYLE_ID = "fntv-hot-updates-style";
  var BLOCK_KEY = "fntv-hot-blocked";
  var DAILY_VISIBLE_KEY = "fnos-show-daily";
  var WD_CN = ["\u5468\u4E00", "\u5468\u4E8C", "\u5468\u4E09", "\u5468\u56DB", "\u5468\u4E94", "\u5468\u516D", "\u5468\u65E5"];
  function shouldInject() {
    const h = location.href.toLowerCase();
    return !h.startsWith("file:") && !h.includes("/login") && /^https?:\/\//.test(h);
  }
  var _lastHotHome = null;
  function isHomePage() {
    const href = location.href.toLowerCase();
    const path = (location.pathname || "/").toLowerCase();
    if (/\/v\/(tv|movie|anime|cartoon|documentary|variety|show)/.test(href)) return false;
    if (/\/play($|\/|#)/.test(href) || /\/watch($|\/|#)/.test(href)) return false;
    if (/\/search/.test(href)) return false;
    if (/\/(library|category|genre|channel|list|rank|ranking)/.test(href)) return false;
    if (/\/(mine|my|user|account|setting|settings|favorite|favourite|history|collection|subscribe)/.test(href)) return false;
    const segs = path.split("/").filter(Boolean);
    return segs.length <= 1;
  }
  function syncHomeVisibility() {
    const home = isHomePage();
    if (home === _lastHotHome) return;
    _lastHotHome = home;
    const tab = document.getElementById("fntv-hot-tab");
    const panel = document.getElementById("fntv-hot-panel");
    if (!tab || !panel) return;
    if (home) {
      tab.style.display = "";
      panel.style.display = "";
      logger_default.info("[hotUpdates] \u9996\u9875\uFF1A\u663E\u793A\u6BCF\u65E5\u653E\u9001\u6D6E\u7A97");
    } else {
      tab.style.display = "none";
      panel.style.display = "none";
      panel.classList.remove("open");
      logger_default.info("[hotUpdates] \u975E\u9996\u9875\uFF1A\u9690\u85CF\u6BCF\u65E5\u653E\u9001\u6D6E\u7A97\uFF08\u907F\u514D\u906E\u6321\uFF09");
    }
  }
  function applyDailyVisibility() {
    const on = localStorage.getItem(DAILY_VISIBLE_KEY) !== "0";
    const tab = document.getElementById("fntv-hot-tab");
    const panel = document.getElementById("fntv-hot-panel");
    if (on) {
      if (!tab && !panel) {
        buildPanel();
        syncHomeVisibility();
      }
    } else {
      if (tab) tab.remove();
      if (panel) panel.remove();
      _lastHotHome = null;
    }
  }
  function getBlockedSet() {
    try {
      const arr = JSON.parse(localStorage.getItem(BLOCK_KEY) || "[]");
      return new Set(Array.isArray(arr) ? arr.filter((x) => typeof x === "string") : []);
    } catch {
      return /* @__PURE__ */ new Set();
    }
  }
  function addBlocked(key) {
    const s = getBlockedSet();
    s.add(key);
    try {
      localStorage.setItem(BLOCK_KEY, JSON.stringify([...s]));
    } catch {
    }
  }
  function resetBlocked() {
    try {
      localStorage.removeItem(BLOCK_KEY);
    } catch {
    }
  }
  function injectStyle() {
    if (document.getElementById(STYLE_ID)) return;
    const css = `
/* ===== \u5BAB\u706F\u6309\u94AE \u2014\u2014 \u60AC\u6D6E\u53D1\u5149\u3001\u8109\u51B2\u547C\u5438\u3001\u4E00\u773C\u53EF\u89C1 ===== */
#fntv-hot-tab {
  /* \u9ED8\u8BA4\uFF08\u6837\u5F0F 1 / \u975E\u9996\u9875\uFF09\uFF1A\u6700\u521D\u53F3\u4E0B\u89D2\u4F4D\u7F6E */
  position: fixed; left: auto; right: 20px; top: auto; bottom: 24px; z-index: 99998;
  display: flex; align-items: center; gap: 8px;
  padding: 10px 18px; border-radius: 16px; cursor: pointer; user-select: none;
  font-size: 14px; font-weight: 700; color: #fff; letter-spacing: .5px;
  background: linear-gradient(135deg, #ff6b35, #f7418f, #c94bcb);
  background-size: 200% 200%;
  animation: fntv-gongdeng-grad 4s ease infinite, fntv-gongdeng-pulse 2.5s ease-in-out infinite;
  border: 1.5px solid rgba(255,255,255,.55);
  box-shadow:
    0 0 20px rgba(255,107,53,.45),
    0 0 50px rgba(247,65,143,.28),
    0 8px 32px rgba(0,0,0,.35),
    inset 0 1px 0 rgba(255,255,255,.45);
  transition: transform .2s ease, box-shadow .2s ease, right .3s ease, bottom .3s ease;
}

@keyframes fntv-gongdeng-grad {
  0%,100% { background-position: 0% 50%; }
  50% { background-position: 100% 50%; }
}
@keyframes fntv-gongdeng-pulse {
  0%,100% { box-shadow:
    0 0 20px rgba(255,107,53,.45), 0 0 50px rgba(247,65,143,.28),
    0 8px 32px rgba(0,0,0,.35), inset 0 1px 0 rgba(255,255,255,.45); }
  50% { box-shadow:
    0 0 30px rgba(255,107,53,.60), 0 0 70px rgba(247,65,143,.40),
    0 8px 36px rgba(0,0,0,.40), inset 0 1px 0 rgba(255,255,255,.55); }
}
#fntv-hot-tab:hover {
  transform: translateY(-3px) scale(1.04);
  box-shadow:
    0 0 28px rgba(255,107,53,.58), 0 0 68px rgba(247,65,143,.42),
    0 12px 40px rgba(0,0,0,.40), inset 0 1px 0 rgba(255,255,255,.55);
  animation: none;
  background: linear-gradient(135deg, #ff8c5a, #f76aa3, #d96bd6);
}
#fntv-hot-tab svg { width: 16px; height: 16px; display: block; filter: drop-shadow(0 0 4px rgba(255,255,255,.6)); }

@keyframes fntv-gongdeng-enter {
  0%   { opacity: 0; transform: translateY(20px) scale(.7); }
  60%  { opacity: 1; transform: translateY(-4px) scale(1.03); }
  100% { opacity: 1; transform: translateY(0) scale(1); }
}
#fntv-hot-tab.entering { animation: fntv-gongdeng-enter .5s ease forwards; }

/* ===== \u6DB2\u6001\u73BB\u7483\u9762\u677F ===== */
#fntv-hot-panel {
  /* \u9ED8\u8BA4\uFF08\u6837\u5F0F 1 / \u975E\u9996\u9875\uFF09\uFF1A\u6700\u521D\u53F3\u4E0B\u89D2\uFF0C\u70B9\u5F00\u5728\u6309\u94AE\u6B63\u4E0A\u65B9\u5C55\u5F00 */
  position: fixed; left: auto; right: 20px; top: auto; bottom: 78px; z-index: 99999;
  width: 340px; max-height: 74vh; display: flex; flex-direction: column;
  border-radius: 20px; overflow: hidden; pointer-events: none;
  opacity: 0; visibility: hidden; transform: translateY(14px) scale(.97);
  transition: opacity .25s ease, transform .25s ease, visibility .25s ease;
  /* [lc-369] \u5F7B\u5E95\u79FB\u9664 backdrop-filter\uFF1A\u900F\u660E\u7A97\u53E3\u4E0B blur/saturate \u662F GPU \u5D29\u6E83\u5143\u51F6\uFF0C
     fnOS/Electron \u7EC4\u5408\u5373\u4F7F blur(18px) \u653E\u4E00\u4F1A\u4E5F\u4F1A\u672A\u54CD\u5E94\u3002\u6539\u7528\u9AD8\u4E0D\u900F\u660E\u5EA6\u7EAF\u8272\u80CC\u666F\uFF0C
     \u727A\u7272\u6BDB\u73BB\u7483\u6548\u679C\u6362\u53D6\u7A33\u5B9A\u6027\u2014\u2014\u529F\u80FD\u53EF\u7528 > \u597D\u770B\u4F46\u5361\u6B7B\u3002 */
  background: rgba(24,26,34,.92);
  border: 1px solid rgba(255,255,255,.18);
  box-shadow:
    0 20px 70px rgba(0,0,0,.50),
    0 0 40px rgba(255,107,53,.08),
    inset 0 1px 0 rgba(255,255,255,.30),
    inset 0 -1px 0 rgba(255,255,255,.06);
  color: #f2f3f7;
  font-family: -apple-system, BlinkMacSystemFont, "PingFang SC", "Microsoft YaHei", sans-serif;
}
#fntv-hot-panel.open { opacity: 1; visibility: visible; transform: none; pointer-events: auto; }

#fntv-hot-head {
  display: flex; align-items: center; justify-content: space-between;
  padding: 13px 16px 11px;
  background: linear-gradient(135deg, rgba(255,107,53,.15), rgba(247,65,143,.10));
  border-bottom: 1px solid rgba(255,255,255,.12);
}
#fntv-hot-head .t { font-size: 15px; font-weight: 800;
  background: linear-gradient(135deg,#ff8c5a,#f76aae,#c94bcb);
  -webkit-background-clip: text; -webkit-text-fill-color: transparent; }
#fntv-hot-head .s { font-size: 11px; opacity:.58; margin-top: 2px; }
#fntv-hot-close { width: 26px; height: 26px; border: none; border-radius: 50%;
  background: rgba(255,255,255,.12); color: #fff; cursor: pointer; font-size: 15px;
  line-height: 1; display: flex; align-items: center; justify-content: center;
  transition: background .15s; }
#fntv-hot-close:hover { background: rgba(255,255,255,.24); }

/* \u6570\u636E\u6E90\u5206\u6BB5\u63A7\u4EF6\uFF08Bangumi / TMDB\uFF09 */
#fntv-hot-src { display: flex; gap: 6px; padding: 9px 14px 4px; }
/* \u6392\u5E8F\u5206\u6BB5\u63A7\u4EF6 */
#fntv-hot-seg { display: flex; gap: 6px; padding: 4px 14px 6px; }
.fntv-seg-btn { flex: 1; padding: 6px 0; border: 1px solid rgba(255,255,255,.16);
  border-radius: 10px; background: rgba(255,255,255,.05); color: #f2f3f7;
  font-size: 12.5px; font-weight: 600; cursor: pointer; text-align: center;
  transition: all .15s ease; }
.fntv-seg-btn:hover { background: rgba(255,255,255,.12); }
.fntv-seg-btn.active {
  background: linear-gradient(135deg, #ff6b35, #f7418f);
  border-color: rgba(255,255,255,.4);
  box-shadow: 0 2px 12px rgba(255,107,53,.35), inset 0 1px 0 rgba(255,255,255,.4);
}

#fntv-hot-body { overflow-y: auto; padding: 6px 10px 10px; }
#fntv-hot-body::-webkit-scrollbar { width: 5px; }
#fntv-hot-body::-webkit-scrollbar-thumb { background: rgba(255,255,255,.18); border-radius: 3px; }

.fntv-hot-group { font-size: 11px; font-weight: 700; letter-spacing: 1px;
  color: rgba(255,255,255,.55); padding: 10px 4px 5px; display:flex; align-items:center; gap:6px; }
.fntv-hot-group.today { color: #ffd666; }
.fntv-hot-group.today::after { content: ''; flex: 1; height: 1px;
  background: linear-gradient(90deg, rgba(255,214,102,.5), rgba(255,214,102,0)); }

.fntv-hot-card { position: relative; display: flex; gap: 11px; padding: 10px;
  border-radius: 13px; cursor: pointer; transition: background .15s ease, transform .15s ease;
  border: 1px solid transparent; }
.fntv-hot-card:hover {
  background: rgba(255,255,255,.09);
  transform: translateX(-3px);
  border-color: rgba(255,107,53,.22);
  box-shadow: 0 4px 16px rgba(0,0,0,.20);
}
.fntv-hot-poster { width: 54px; height: 77px; border-radius: 9px; object-fit: cover;
  flex: 0 0 auto; background: rgba(255,255,255,.07);
  border: 1px solid rgba(255,255,255,.15);
  transition: transform .2s ease; }
.fntv-hot-card:hover .fntv-hot-poster { transform: scale(1.06); }
.fntv-hot-meta { flex: 1; min-width: 0; display: flex; flex-direction: column; }
.fntv-hot-title { font-size: 13.5px; font-weight: 650; line-height: 1.32;
  display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
.fntv-hot-sub { font-size: 11px; opacity:.65; margin-top: 4px; line-height: 1.4; }
.fntv-hot-badge { display: inline-flex; align-items: center; gap: 4px; margin-top: 6px;
  font-size: 10.5px; flex-wrap: wrap; }
.fntv-hot-wd { background: rgba(120,180,255,.26); padding: 1.5px 7.5px; border-radius: 999px; color: #a8cfff; }
.fntv-hot-rt { background: rgba(255,200,90,.20); padding: 1.5px 7.5px; border-radius: 999px; color: #ffd666; }
.fntv-hot-tp { background: rgba(140,220,160,.22); padding: 1.5px 7.5px; border-radius: 999px; color: #9be3b0; }
.fntv-hot-yr { background: rgba(255,255,255,.14); padding: 1.5px 7.5px; border-radius: 999px; color: #e8e8ee; }

/* [lc-460] \u5DF2\u5165\u5E93\u5FBD\u6807\uFF1A\u547D\u4E2D\u98DE\u725B\u5F71\u89C6\u5E93\u7D22\u5F15\u7684\u5361\u7247\u663E\u793A\u4E8E\u8BC4\u5206(\u2605)\u4E4B\u540E\uFF0C\u5185\u8054\u80F6\u56CA */
.fntv-hot-inlib { background: rgba(46,204,113,.22); color: #6fe39a;
  padding: 1.5px 7.5px; border-radius: 999px; font-weight: 600; }

/* \u4E0D\u611F\u5174\u8DA3\u6309\u94AE\uFF1A\u9ED8\u8BA4\u9690\u85CF\uFF0Chover \u5361\u7247\u65F6\u6D6E\u73B0\u4E8E\u53F3\u4E0A\u89D2 */
.fntv-hot-block { position: absolute; top: 6px; right: 6px;
  width: 22px; height: 22px; border: none; border-radius: 50%;
  background: rgba(0,0,0,.45); color: #fff; font-size: 13px; line-height: 1;
  display: flex; align-items: center; justify-content: center; cursor: pointer;
  opacity: 0; transform: scale(.7); transition: opacity .15s, transform .15s, background .15s; }
.fntv-hot-card:hover .fntv-hot-block { opacity: 1; transform: scale(1); }
.fntv-hot-block:hover { background: rgba(255,80,80,.85); }

/* \u5C4F\u853D\u6062\u590D\u6761 */
#fntv-hot-reset { display: none; padding: 8px 14px; text-align: center;
  font-size: 11.5px; color: rgba(255,255,255,.6); cursor: pointer;
  border-top: 1px solid rgba(255,255,255,.1); }
#fntv-hot-reset:hover { color: #ffd666; }

#fntv-hot-foot { display: flex; align-items: center; justify-content: space-between;
  padding: 7px 14px 9px; font-size: 11px; line-height: 1.4;
  color: rgba(255,255,255,.42); border-top: 1px solid rgba(255,255,255,.08); }
#fntv-hot-foot-time { flex: 1 1 auto; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
#fntv-hot-refresh { flex: 0 0 auto; margin-left: 10px; padding: 3px 9px; cursor: pointer;
  font-size: 11px; color: rgba(255,255,255,.72); background: rgba(255,255,255,.1);
  border: 1px solid rgba(255,255,255,.16); border-radius: 10px; transition: background .15s, color .15s; }
#fntv-hot-refresh:hover { background: rgba(255,214,102,.22); color: #ffd666; }
#fntv-hot-refresh:disabled { opacity: .5; cursor: default; }
#fntv-hot-refresh.loading::after { content: "\u2026"; }

.fntv-hot-loading, .fntv-hot-empty, .fntv-hot-err {
  padding: 30px 16px; text-align: center; font-size: 12.5px; opacity:.78; line-height: 1.6;
}
.fntv-hot-warn {
  margin: 8px 10px; padding: 7px 10px; border-radius: 8px; font-size: 11.5px; line-height: 1.5;
  color: #ffd666; background: rgba(255,180,60,.12); border: 1px solid rgba(255,180,60,.28);
}

/* ===== [lc-543] \u6D45\u8272\u4E3B\u9898\uFF1A\u8DDF\u968F fnOS \u7CFB\u7EDF\u6D45\u8272\u6A21\u5F0F\uFF08panel \u5E26 .fntv-hot-light \u65F6\u542F\u7528\uFF09===== */
#fntv-hot-panel.fntv-hot-light {
  background: rgba(255,255,255,.94);
  border: 1px solid rgba(0,0,0,.12);
  color: #1f2330;
  box-shadow:
    0 20px 70px rgba(0,0,0,.22),
    0 0 40px rgba(255,107,53,.06),
    inset 0 1px 0 rgba(255,255,255,.85);
}
#fntv-hot-panel.fntv-hot-light #fntv-hot-head {
  background: linear-gradient(135deg, rgba(255,107,53,.10), rgba(247,65,143,.07));
  border-bottom: 1px solid rgba(0,0,0,.08);
}
#fntv-hot-panel.fntv-hot-light #fntv-hot-head .s { opacity: .5; }
#fntv-hot-panel.fntv-hot-light #fntv-hot-close {
  background: rgba(0,0,0,.06); color: #1f2330;
}
#fntv-hot-panel.fntv-hot-light #fntv-hot-close:hover { background: rgba(0,0,0,.12); }
#fntv-hot-panel.fntv-hot-light .fntv-seg-btn {
  border-color: rgba(0,0,0,.12); background: rgba(0,0,0,.04); color: #1f2330;
}
#fntv-hot-panel.fntv-hot-light .fntv-seg-btn:hover { background: rgba(0,0,0,.08); }
#fntv-hot-panel.fntv-hot-light .fntv-seg-btn.active {
  background: linear-gradient(135deg, #ff6b35, #f7418f);
  border-color: rgba(0,0,0,.15); color: #fff;
  box-shadow: 0 2px 12px rgba(255,107,53,.30), inset 0 1px 0 rgba(255,255,255,.4);
}
#fntv-hot-panel.fntv-hot-light #fntv-hot-body::-webkit-scrollbar-thumb { background: rgba(0,0,0,.18); }
#fntv-hot-panel.fntv-hot-light .fntv-hot-group { color: rgba(0,0,0,.5); }
#fntv-hot-panel.fntv-hot-light .fntv-hot-group.today { color: #d4880a; }
#fntv-hot-panel.fntv-hot-light .fntv-hot-group.today::after {
  background: linear-gradient(90deg, rgba(212,136,10,.5), rgba(212,136,10,0)); }
#fntv-hot-panel.fntv-hot-light .fntv-hot-card:hover {
  background: rgba(0,0,0,.05); border-color: rgba(255,107,53,.30);
  box-shadow: 0 4px 16px rgba(0,0,0,.12); }
#fntv-hot-panel.fntv-hot-light .fntv-hot-poster {
  background: rgba(0,0,0,.06); border: 1px solid rgba(0,0,0,.12); }
#fntv-hot-panel.fntv-hot-light .fntv-hot-title { color: #1f2330; }
#fntv-hot-panel.fntv-hot-light .fntv-hot-sub { color: rgba(0,0,0,.55); }
#fntv-hot-panel.fntv-hot-light .fntv-hot-block { background: rgba(0,0,0,.35); color: #fff; }
#fntv-hot-panel.fntv-hot-light .fntv-hot-wd { background: rgba(120,180,255,.30); color: #1b5ec0; }
#fntv-hot-panel.fntv-hot-light .fntv-hot-rt { background: rgba(255,200,90,.32); color: #a9780a; }
#fntv-hot-panel.fntv-hot-light .fntv-hot-tp { background: rgba(140,220,160,.34); color: #1f8a48; }
#fntv-hot-panel.fntv-hot-light .fntv-hot-yr { background: rgba(0,0,0,.08); color: #3a3f4d; }
#fntv-hot-panel.fntv-hot-light .fntv-hot-inlib { background: rgba(46,204,113,.24); color: #1c8a4c; }
#fntv-hot-panel.fntv-hot-light #fntv-hot-reset {
  color: rgba(0,0,0,.5); border-top: 1px solid rgba(0,0,0,.08); }
#fntv-hot-panel.fntv-hot-light #fntv-hot-reset:hover { color: #d4880a; }
#fntv-hot-panel.fntv-hot-light #fntv-hot-foot {
  color: rgba(0,0,0,.45); border-top: 1px solid rgba(0,0,0,.08); }
#fntv-hot-panel.fntv-hot-light #fntv-hot-refresh {
  color: rgba(0,0,0,.6); background: rgba(0,0,0,.05);
  border: 1px solid rgba(0,0,0,.12); }
#fntv-hot-panel.fntv-hot-light #fntv-hot-refresh:hover { background: rgba(255,180,60,.22); color: #a9780a; }
#fntv-hot-panel.fntv-hot-light .fntv-hot-warn {
  color: #a9780a; background: rgba(255,180,60,.14); border: 1px solid rgba(255,180,60,.30); }
#fntv-hot-panel.fntv-hot-light .fntv-hot-loading,
#fntv-hot-panel.fntv-hot-light .fntv-hot-empty,
#fntv-hot-panel.fntv-hot-light .fntv-hot-err { color: rgba(0,0,0,.6); }
`;
    const el = document.createElement("style");
    el.id = STYLE_ID;
    el.textContent = css;
    (document.head || document.documentElement).appendChild(el);
  }
  function bestImage(images) {
    if (!images || typeof images !== "object") return "";
    const raw = images.common || images.grid || images.medium || images.large || images.small || "";
    return raw.replace(/^http:\/\//i, "https://");
  }
  function weekdayCnOf(it) {
    const w = it.air_weekday;
    if (typeof w === "number" && w >= 1 && w <= 7) return WD_CN[w - 1];
    return it.weekdayCn || "";
  }
  function renderBgCard(it) {
    const img = bestImage(it.images);
    const titleCn = it.name_cn || "";
    const titleOrig = it.name || "";
    const title = titleCn || titleOrig || "\u672A\u77E5";
    const sub = [weekdayCnOf(it) ? `\u6BCF\u5468${weekdayCnOf(it)}\u66F4\u65B0` : "", it.eps ? `${it.eps} \u8BDD` : ""].filter(Boolean).join(" \xB7 ") || "\u6B63\u5728\u653E\u9001";
    const wd = weekdayCnOf(it) ? `<span class="fntv-hot-wd">${weekdayCnOf(it)}</span>` : "";
    const rt = typeof it.rating === "number" && it.rating ? `<span class="fntv-hot-rt">\u2605 ${it.rating.toFixed(1)}</span>` : "";
    return `
  <div class="fntv-hot-card" data-id="bg|${it.id}" data-url="${it.url}" data-title-cn="${escapeHtml(titleCn)}" data-title="${escapeHtml(titleOrig)}">
    ${img ? `<img class="fntv-hot-poster" data-poster="${img}" referrerpolicy="no-referrer" loading="lazy" alt="">` : `<div class="fntv-hot-poster"></div>`}
    <div class="fntv-hot-meta">
      <div class="fntv-hot-title">${escapeHtml(title)}</div>
      <div class="fntv-hot-sub">${escapeHtml(sub)}</div>
      <div class="fntv-hot-badge">${wd}${rt}</div>
    </div>
    <button class="fntv-hot-block" title="\u4E0D\u611F\u5174\u8DA3" data-id="bg|${it.id}">\u2715</button>
  </div>`;
  }
  function renderTmdbCard(it) {
    const img = bestImage(it.images);
    const titleCn = it.name_cn || "";
    const titleOrig = it.name || "";
    const title = titleCn || titleOrig || "\u672A\u77E5";
    const tp = it.mediaType === "movie" ? "\u7535\u5F71" : "\u5267\u96C6";
    const yr = it.year ? `<span class="fntv-hot-yr">${escapeHtml(it.year)}</span>` : "";
    const rt = typeof it.rating === "number" && it.rating ? `<span class="fntv-hot-rt">\u2605 ${it.rating.toFixed(1)}</span>` : "";
    return `
  <div class="fntv-hot-card" data-id="tm|${it.id}" data-url="${it.url}" data-title-cn="${escapeHtml(titleCn)}" data-title="${escapeHtml(titleOrig)}">
    ${img ? `<img class="fntv-hot-poster" data-poster="${img}" referrerpolicy="no-referrer" loading="lazy" alt="">` : `<div class="fntv-hot-poster"></div>`}
    <div class="fntv-hot-meta">
      <div class="fntv-hot-title">${escapeHtml(title)}</div>
      <div class="fntv-hot-sub">${escapeHtml(tp)}</div>
      <div class="fntv-hot-badge"><span class="fntv-hot-tp">${tp}</span>${yr}${rt}</div>
    </div>
    <button class="fntv-hot-block" title="\u4E0D\u611F\u5174\u8DA3" data-id="tm|${it.id}">\u2715</button>
  </div>`;
  }
  var _posterCache = /* @__PURE__ */ new Map();
  function hydratePosters(root) {
    const imgs = Array.from(root.querySelectorAll("img.fntv-hot-poster[data-poster]"));
    if (!imgs.length) return;
    const CONCURRENCY2 = 5;
    let cursor = 0;
    const worker = () => {
      while (cursor < imgs.length) {
        const el = imgs[cursor++];
        const url = el.getAttribute("data-poster");
        if (!url) continue;
        el.removeAttribute("data-poster");
        const cached = _posterCache.get(url);
        if (cached) {
          el.src = cached;
          continue;
        }
        const isDouban = /doubanio\.com/i.test(url);
        const req = ipcRenderer.invoke(isDouban ? "douban:image" : "tmdb:image", url);
        const timeout = new Promise((resolve) => setTimeout(() => resolve(null), 8e3));
        Promise.race([req, timeout]).then((r) => {
          if (r && r.ok && r.dataUrl) {
            _posterCache.set(url, r.dataUrl);
            el.src = r.dataUrl;
          }
        }).catch(() => {
        }).finally(worker);
        return;
      }
    };
    for (let i = 0; i < Math.min(CONCURRENCY2, imgs.length); i++) worker();
  }
  function todayBangumiWeekday() {
    return ((/* @__PURE__ */ new Date()).getDay() + 6) % 7 + 1;
  }
  function renderBgBody(items, mode) {
    if (!items.length) return `<div class="fntv-hot-empty">\u6682\u65E0\u6B63\u5728\u653E\u9001\u7684\u6761\u76EE</div>`;
    if (mode === "weekday") {
      const groups = {};
      for (const it of items) {
        const w = typeof it.air_weekday === "number" && it.air_weekday >= 1 && it.air_weekday <= 7 ? it.air_weekday : 99;
        (groups[w] = groups[w] || []).push(it);
      }
      const today = todayBangumiWeekday();
      const order = Object.keys(groups).map(Number).sort((a, b) => {
        const rank = (w) => w === 99 ? 999 : (w - today + 7) % 7;
        return rank(a) - rank(b);
      });
      let html = "";
      for (const w of order) {
        const isToday = w === today;
        const label = w >= 1 && w <= 7 ? WD_CN[w - 1] : "\u5176\u4ED6";
        groups[w].sort((a, b) => (b.collectionTotal || 0) - (a.collectionTotal || 0));
        html += `<div class="fntv-hot-group${isToday ? " today" : ""}">${label}${isToday ? " \xB7 \u4ECA\u5929" : ""}</div>` + groups[w].map(renderBgCard).join("");
      }
      return html;
    }
    const sorted = items.slice().sort((a, b) => (b.collectionTotal || 0) - (a.collectionTotal || 0));
    return sorted.map(renderBgCard).join("");
  }
  function renderTmdbBody(items, mode) {
    if (!items.length) return `<div class="fntv-hot-empty">\u6682\u65E0\u6570\u636E\uFF08\u6570\u636E\u6E90\u672A\u8FD4\u56DE\u5185\u5BB9\uFF0C\u8BE6\u89C1\u65E5\u5FD7 [\u8C46\u74E3\u8BCA\u65AD]/[TMDB\u8BCA\u65AD]\uFF09</div>`;
    let list = items;
    if (mode === "tv") list = items.filter((it) => it.mediaType === "tv");
    else if (mode === "movie") list = items.filter((it) => it.mediaType === "movie");
    const sorted = list.slice().sort((a, b) => {
      if (mode === "new") return (b.year || 0) - (a.year || 0);
      return (b.popularity || 0) - (a.popularity || 0);
    });
    return sorted.map(renderTmdbCard).join("");
  }
  function escapeHtml(s) {
    return String(s).replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]);
  }
  function detectHotLightMode() {
    const candidates = [
      document.querySelector(".fnos-tv-page"),
      document.body,
      document.documentElement
    ];
    for (const el of candidates) {
      if (!el) continue;
      try {
        const cs = getComputedStyle(el);
        const bg = cs.backgroundColor;
        const m = bg.match(/rgba?\((\d+),\s*(\d+),\s*(\d+)(?:,\s*([\d.]+))?\)/);
        if (!m) continue;
        const alpha = m[4] !== void 0 ? parseFloat(m[4]) : 1;
        if (alpha < 0.05) continue;
        const r = parseInt(m[1], 10) / 255;
        const g = parseInt(m[2], 10) / 255;
        const b = parseInt(m[3], 10) / 255;
        const lum = 0.2126 * r + 0.7152 * g + 0.0722 * b;
        return lum > 0.5;
      } catch (_) {
      }
    }
    return false;
  }
  function applyHotTheme() {
    const panel = document.getElementById("fntv-hot-panel");
    if (!panel) return;
    panel.classList.toggle("fntv-hot-light", detectHotLightMode());
  }
  var _libIndex = null;
  var _libLoading = false;
  var _libWaiters = [];
  var _diskInit = false;
  function readIndexFromDisk() {
    return ipcRenderer.invoke("library-index:read").then((r) => r && r.ok && Array.isArray(r.items) && r.items.length ? r.items : null).catch(() => null);
  }
  function writeIndexToDisk(items) {
    ipcRenderer.invoke("library-index:write", items).catch(() => {
    });
  }
  function ensureLibraryIndex() {
    if (_libIndex && _libIndex.length) return Promise.resolve(_libIndex);
    if (_libLoading) {
      return new Promise((resolve) => {
        const t2 = setInterval(() => {
          if (_libIndex && _libIndex.length) {
            clearInterval(t2);
            resolve(_libIndex);
          }
        }, 200);
        setTimeout(() => {
          clearInterval(t2);
          resolve(_libIndex || []);
        }, 4e3);
      });
    }
    if (!_diskInit) {
      _diskInit = true;
      _libLoading = true;
      return new Promise((resolve) => {
        readIndexFromDisk().then((cached) => {
          if (cached && cached.length) {
            _libIndex = cached;
            _libLoading = false;
            _libWaiters.forEach((r) => r(_libIndex));
            _libWaiters = [];
            logger_default.info("[hotUpdates] \u7D22\u5F15\u4ECE\u78C1\u76D8\u7F13\u5B58\u52A0\u8F7D", cached.length, "\u9879, \u540E\u53F0\u5F02\u6B65\u91CD\u5EFA\u66F4\u65B0\u4E2D\u2026");
            try {
              markInLibrary(document);
            } catch {
            }
            rebuildIndexAsync();
            resolve(_libIndex);
          } else {
            _libLoading = false;
            resolve(ensureLibraryIndex());
          }
        }).catch(() => {
          _libLoading = false;
          resolve(ensureLibraryIndex());
        });
      });
    }
    _libLoading = true;
    return new Promise((resolve) => {
      buildIndex().then((items) => {
        _libIndex = items.length ? items : null;
        _libLoading = false;
        _libWaiters.forEach((r) => r(items));
        _libWaiters = [];
        if (items.length) {
          writeIndexToDisk(items);
          try {
            markInLibrary(document);
          } catch {
          }
        }
        resolve(items);
      });
    });
  }
  function rebuildIndexAsync() {
    _libLoading = true;
    buildIndex().then((items) => {
      _libLoading = false;
      if (items.length) {
        _libIndex = items;
        writeIndexToDisk(items);
        logger_default.info("[hotUpdates] \u540E\u53F0\u91CD\u5EFA\u7D22\u5F15\u5B8C\u6210:", items.length, "\u9879, \u5DF2\u5199\u76D8");
        try {
          markInLibrary(document);
        } catch {
        }
      }
    }).catch(() => {
      _libLoading = false;
    });
  }
  function buildIndex() {
    return fetchLibraryItems(location.origin).then((items) => {
      if (items.length) {
        logger_default.info("[hotUpdates] \u98DE\u725B\u5F71\u89C6\u5E93\u7D22\u5F15\u6784\u5EFA\u5B8C\u6210", items.length, "\u9879 (item/list API \u4E3B\u6E90)");
        return items;
      }
      logger_default.info("[hotUpdates] item/list \u8FD4\u56DE 0 \u9879 \u2192 \u515C\u5E95: iframe \u6EDA\u52A8\u6293\u53D6 /v/list/all");
      return scrapeAllViaIframe();
    });
  }
  function scrapeAllViaIframe() {
    return new Promise((resolve) => {
      const base = location.origin;
      const iframe = document.createElement("iframe");
      iframe.style.cssText = "position:fixed;top:0;left:0;width:100vw;height:100vh;z-index:-1;opacity:0;border:none;pointer-events:none";
      iframe.src = base + "/v/list/all";
      const map = /* @__PURE__ */ new Map();
      let attempts = 0;
      let lastCount = 0;
      let stableRounds = 0;
      const MAX_ROUNDS = 200;
      const STABLE_ROUNDS = 6;
      const finish = () => {
        try {
          iframe.remove();
        } catch {
        }
        const idx = Array.from(map.values());
        logger_default.info("[hotUpdates] \u98DE\u725B\u5F71\u89C6\u5E93\u7D22\u5F15\u6784\u5EFA\u5B8C\u6210", idx.length, "\u9879 (rounds=" + attempts + ")");
        resolve(idx);
      };
      const SCROLL_STEP = 400;
      const scrollAll = (doc) => {
        try {
          const w = doc.defaultView || doc.parentWindow;
          if (w) w.scrollBy(0, SCROLL_STEP);
        } catch {
        }
        const els = doc.querySelectorAll("*");
        els.forEach((el) => {
          try {
            if (el.scrollHeight > el.clientHeight + 8) el.scrollTop += SCROLL_STEP;
          } catch {
          }
        });
      };
      const poll = () => {
        var _a;
        attempts++;
        try {
          const doc = iframe.contentDocument || ((_a = iframe.contentWindow) == null ? void 0 : _a.document);
          if (!doc) {
            if (attempts < 30) setTimeout(poll, 400);
            else finish();
            return;
          }
          const links = doc.querySelectorAll('a[href*="/v/tv/"],a[href*="/v/movie/"]');
          if (links.length < 5 && attempts < 30) {
            setTimeout(poll, 400);
            return;
          }
          links.forEach((a) => {
            const href = a.getAttribute("href") || "";
            const m = href.match(/\/v\/(tv|movie)\/([a-f0-9]{32})/);
            if (!m || map.has(m[2])) return;
            let el = a, title = "";
            for (let d = 0; d < 5 && !title; d++) {
              const t2 = (el.textContent || "").trim().replace(/\s+/g, " ");
              if (t2.length > 4) title = t2;
              el = el.parentElement;
            }
            if (!title) title = (a.getAttribute("title") || "").trim();
            if (!title) return;
            let poster = "";
            const collectImg = (root) => {
              const im = root && root.querySelector ? root.querySelector("img") : null;
              if (im) {
                const s = im.currentSrc || im.src || im.getAttribute("src") || "";
                if (s && (s.includes("/v/api/v1/sys/img/") || /^https?:/i.test(s))) return s;
              }
              return "";
            };
            poster = collectImg(a);
            if (!poster) {
              let p = a.parentElement;
              for (let d = 0; d < 12 && !poster; d++) {
                poster = collectImg(p);
                p = p && p.parentElement;
              }
            }
            if (poster && poster.startsWith("/")) poster = base + poster;
            map.set(m[2], { title, href: base + "/v/" + m[1] + "/" + m[2], mediaType: m[1], poster });
          });
          scrollAll(doc);
          const nowCount = map.size;
          if (nowCount === lastCount) stableRounds++;
          else {
            stableRounds = 0;
            lastCount = nowCount;
          }
          if (stableRounds >= STABLE_ROUNDS || attempts >= MAX_ROUNDS) finish();
          else setTimeout(poll, 400);
        } catch (e) {
          if (attempts < 30) setTimeout(poll, 400);
          else finish();
        }
      };
      iframe.onload = () => setTimeout(poll, 500);
      iframe.onerror = () => {
        try {
          iframe.remove();
        } catch {
        }
        resolve([]);
      };
      document.body.appendChild(iframe);
    });
  }
  function normalizeTitle(s) {
    return (s || "").toLowerCase().replace(/\s+/g, "").replace(/[：:·・\-—~～]/g, "").replace(/[★☆⭐]/g, "").replace(/^\d+(\.\d+)?\s*分?\s*/g, "").replace(/共\s*\d+\s*季/g, "").replace(/第\s*[一二三四五六七八九十\d]+\s*季/g, "").replace(/season\s*[一二三四五六七八九十\d]+/gi, "").replace(/[一二三四五六七八九十\d]+\s*(季|期|シーズン)/g, "").replace(/[·・]s\d+\b/g, "").replace(/\b\d{4}[-–]\d{4}\b/g, "").replace(/\b(19|20)\d{2}\b/g, "").replace(/[《》「」『』【】（）()]/g, "");
  }
  function matchLibrary(titleCn, titleOrig) {
    if (!_libIndex || !_libIndex.length) return null;
    const cands = [titleCn, titleOrig].map(normalizeTitle).filter((x) => x && x.length >= 2);
    if (!cands.length) return null;
    for (const c of cands) for (const it of _libIndex) if (normalizeTitle(it.title) === c) return it.href;
    for (const c of cands) for (const it of _libIndex) {
      const t2 = normalizeTitle(it.title);
      if (t2.includes(c) || c.includes(t2)) return it.href;
    }
    return null;
  }
  function markInLibrary(root) {
    const cards = root.querySelectorAll(".fntv-hot-card");
    logger_default.info("[hotUpdates] markInLibrary: cards=" + cards.length + ", libIndex=" + (_libIndex ? _libIndex.length + " items" : "null"));
    cards.forEach((c) => {
      const titleCn = c.getAttribute("data-title-cn") || "";
      const titleOrig = c.getAttribute("data-title") || "";
      const hit = matchLibrary(titleCn, titleOrig);
      if (hit) logger_default.info("[hotUpdates] \u5DF2\u5165\u5E93\u547D\u4E2D:", (titleCn || titleOrig).substring(0, 30));
      else logger_default.info("[hotUpdates] \u672A\u547D\u4E2D:", (titleCn || titleOrig).substring(0, 30), "| libTitleSample=" + (_libIndex && _libIndex.length ? _libIndex[0].title.substring(0, 20) : ""));
      let badge = c.querySelector(".fntv-hot-inlib");
      if (hit) {
        if (!badge) {
          badge = document.createElement("span");
          badge.className = "fntv-hot-inlib";
          badge.textContent = "\u5DF2\u5165\u5E93";
          const rt = c.querySelector(".fntv-hot-rt");
          const badgeRow = c.querySelector(".fntv-hot-badge");
          if (rt) {
            rt.insertAdjacentElement("afterend", badge);
          } else if (badgeRow) {
            badgeRow.appendChild(badge);
          } else {
            c.appendChild(badge);
          }
        }
      } else if (badge) {
        badge.remove();
      }
    });
  }
  function animateCardsIn(root) {
    if (document.documentElement.classList.contains("fnos-perf")) return;
    const a = window.anime;
    if (!a) return;
    try {
      const cards = root.querySelectorAll(".fntv-hot-card");
      if (!cards.length) return;
      a.animate(cards, {
        opacity: [0, 1],
        translateY: [16, 0],
        scale: [0.96, 1],
        delay: a.stagger(26),
        duration: 430,
        ease: "outExpo"
      });
    } catch {
    }
  }
  function navigateToDetail(href) {
    try {
      history.pushState({}, "", href);
      window.dispatchEvent(new PopStateEvent("popstate"));
      setTimeout(() => {
        const backBtn = !!document.querySelector('button[aria-label="\u8FD4\u56DE"]');
        const seasonRendered = !!document.querySelector('[data-id="details"]') || !!document.querySelector(".fnos-season-2col") || !!document.querySelector('a[href*="/v/person/"]');
        if (!backBtn && !seasonRendered) location.href = href;
      }, 600);
    } catch (e) {
      try {
        location.href = href;
      } catch {
      }
    }
  }
  function fmtFootTime(ts) {
    const d = new Date(ts);
    const now = /* @__PURE__ */ new Date();
    const hh = String(d.getHours()).padStart(2, "0");
    const mm = String(d.getMinutes()).padStart(2, "0");
    if (d.getFullYear() === now.getFullYear() && d.getMonth() === now.getMonth() && d.getDate() === now.getDate()) {
      return `${hh}:${mm}`;
    }
    return `${d.getMonth() + 1}/${d.getDate()} ${hh}:${mm}`;
  }
  function buildPanel() {
    let hotLabel = "TMDB";
    if (document.getElementById(PANEL_ID)) return;
    const tab = document.createElement("div");
    tab.id = "fntv-hot-tab";
    tab.innerHTML = `<span style="font-size:16px;line-height:1;">\u{1F525}</span><span>\u6BCF\u65E5\u653E\u9001</span>`;
    const panel = document.createElement("div");
    panel.id = "fntv-hot-panel";
    panel.innerHTML = `
    <div id="fntv-hot-head">
      <div><div class="t">\u{1F525} \u70ED\u95E8\u5267\u66F4\u65B0</div><div class="s" id="fntv-hot-sub">Bangumi \u6BCF\u65E5\u653E\u9001</div></div>
      <button id="fntv-hot-close" title="\u6536\u8D77">\xD7</button>
    </div>
    <div id="fntv-hot-src">
      <div class="fntv-seg-btn active" data-src="bangumi">Bangumi</div>
      <div class="fntv-seg-btn" data-src="tmdb">TMDB</div>
    </div>
    <div id="fntv-hot-seg">
      <div class="fntv-seg-btn active" data-mode="weekday">\u6309\u661F\u671F</div>
      <div class="fntv-seg-btn" data-mode="hot">\u6309\u70ED\u5EA6</div>
    </div>
    <div id="fntv-hot-body"><div class="fntv-hot-loading">\u23F3 \u6B63\u5728\u52A0\u8F7D\u2026</div></div>
    <div id="fntv-hot-reset"></div>
    <div id="fntv-hot-foot">
      <span id="fntv-hot-foot-time"></span>
      <button id="fntv-hot-refresh" type="button" title="\u5FFD\u7565\u672C\u5730\u7F13\u5B58\uFF0C\u91CD\u65B0\u62C9\u53D6\u6700\u65B0\u6570\u636E">\u21BB \u5237\u65B0</button>
    </div>`;
    document.body.appendChild(tab);
    document.body.appendChild(panel);
    if (!document.documentElement.classList.contains("fnos-perf")) {
      const aTab = window.anime;
      if (aTab) {
        aTab.animate(tab, {
          opacity: [0, 1],
          translateY: [-12, 0],
          scale: [0.85, 1],
          duration: 540,
          ease: "outBack"
        });
      } else {
        requestAnimationFrame(() => {
          requestAnimationFrame(() => {
            tab.classList.add("entering");
            setTimeout(() => tab.classList.remove("entering"), 520);
          });
        });
      }
    }
    let loadedBg = false, loadedTm = false;
    let source = "bangumi";
    let sortMode = "weekday";
    const allBg = [];
    const allTm = [];
    const body = panel.querySelector("#fntv-hot-body");
    const seg = panel.querySelector("#fntv-hot-seg");
    const srcSeg = panel.querySelector("#fntv-hot-src");
    const subEl = panel.querySelector("#fntv-hot-sub");
    const resetEl = panel.querySelector("#fntv-hot-reset");
    const footTimeEl = panel.querySelector("#fntv-hot-foot-time");
    const refreshBtn = panel.querySelector("#fntv-hot-refresh");
    const updateFoot = (res) => {
      const ts = res && typeof res.cachedAt === "number" ? res.cachedAt : 0;
      if (!ts) {
        footTimeEl.textContent = "";
        return;
      }
      footTimeEl.textContent = "\u6570\u636E\u66F4\u65B0\u4E8E " + fmtFootTime(ts) + (res.fromCache ? " \xB7 \u672C\u5730\u7F13\u5B58" : "");
    };
    ipcRenderer.on("hot-data-refreshed", (_ev, payload) => {
      try {
        if (!payload || !payload.data || !payload.data.items) return;
        const panelOpen = panel.classList.contains("open");
        if (payload.source === "bangumi") {
          allBg.length = 0;
          for (const it of payload.data.items || []) allBg.push(it);
          if (source === "bangumi" && panelOpen) {
            updateFoot({ cachedAt: payload.cachedAt, fromCache: true });
            render();
            logger_default.info("[hotUpdates] \u540E\u53F0\u5237\u65B0 Bangumi \u6570\u636E\u5DF2\u63A8\u9001\u66F4\u65B0");
          }
        } else {
          allTm.length = 0;
          for (const it of payload.data.items || []) allTm.push(it);
          if (source !== "bangumi" && panelOpen) {
            updateFoot({ cachedAt: payload.cachedAt, fromCache: true });
            render();
            logger_default.info("[hotUpdates] \u540E\u53F0\u5237\u65B0" + (payload.source === "douban" ? "\u8C46\u74E3" : "TMDB") + "\u6570\u636E\u5DF2\u63A8\u9001\u66F4\u65B0");
          }
        }
      } catch (e) {
        logger_default.error("[hotUpdates] \u540E\u53F0\u5237\u65B0\u63A8\u9001 err", String(e).substring(0, 80));
      }
    });
    const refreshReset = () => {
      const n = getBlockedSet().size;
      if (n > 0) {
        resetEl.style.display = "block";
        resetEl.textContent = `\u5DF2\u5C4F\u853D ${n} \u9879 \xB7 \u70B9\u51FB\u6062\u590D`;
      } else {
        resetEl.style.display = "none";
      }
    };
    const applySourceUi = () => {
      if (source === "bangumi") {
        seg.innerHTML = `
        <div class="fntv-seg-btn${sortMode === "weekday" ? " active" : ""}" data-mode="weekday">\u6309\u661F\u671F</div>
        <div class="fntv-seg-btn${sortMode === "hot" ? " active" : ""}" data-mode="hot">\u6309\u70ED\u5EA6</div>`;
        subEl.textContent = "Bangumi \u6BCF\u65E5\u653E\u9001";
      } else {
        seg.innerHTML = `
        <div class="fntv-seg-btn${sortMode === "new" ? " active" : ""}" data-mode="new">\u6700\u65B0</div>
        <div class="fntv-seg-btn${sortMode === "tv" ? " active" : ""}" data-mode="tv">\u5267\u96C6</div>
        <div class="fntv-seg-btn${sortMode === "movie" ? " active" : ""}" data-mode="movie">\u7535\u5F71</div>`;
        subEl.textContent = hotLabel + " \u6700\u65B0 \xB7 \u5267\u96C6 \xB7 \u7535\u5F71";
      }
      bindSeg();
    };
    const render = () => {
      const blocked = getBlockedSet();
      if (source === "bangumi") {
        const visible = allBg.filter((it) => !blocked.has(`bg|${it.id}`));
        body.innerHTML = renderBgBody(visible, sortMode);
      } else {
        const visible = allTm.filter((it) => !blocked.has(`tm|${it.id}`));
        body.innerHTML = renderTmdbBody(visible, sortMode);
      }
      hydratePosters(body);
      markInLibrary(body);
      animateCardsIn(body);
    };
    const bindSeg = () => {
      seg.querySelectorAll("[data-mode]").forEach((btn) => {
        btn.addEventListener("click", () => {
          const m = btn.getAttribute("data-mode");
          if (!m || m === sortMode) return;
          sortMode = m;
          seg.querySelectorAll("[data-mode]").forEach((b) => b.classList.toggle("active", b.getAttribute("data-mode") === m));
          render();
        });
      });
    };
    srcSeg.querySelectorAll("[data-src]").forEach((btn) => {
      btn.addEventListener("click", () => {
        const s = btn.getAttribute("data-src");
        if (!s || s === source) return;
        source = s;
        sortMode = s === "bangumi" ? "weekday" : "new";
        srcSeg.querySelectorAll("[data-src]").forEach((b) => b.classList.toggle("active", b.getAttribute("data-src") === s));
        applySourceUi();
        render();
        if (source === "bangumi" && !loadedBg) {
          loadedBg = true;
          loadBg();
        }
        if (source === "tmdb" && !loadedTm) {
          loadedTm = true;
          loadTm();
        }
      });
    });
    body.addEventListener("click", (e) => {
      const target = e.target;
      const blockBtn = target.closest(".fntv-hot-block");
      if (blockBtn) {
        const key = blockBtn.getAttribute("data-id") || "";
        const card2 = blockBtn.closest(".fntv-hot-card");
        if (card2) card2.remove();
        if (key) addBlocked(key);
        refreshReset();
        return;
      }
      const card = target.closest(".fntv-hot-card");
      if (!card) return;
      const url = card.getAttribute("data-url");
      const titleCn = card.getAttribute("data-title-cn") || "";
      const titleOrig = card.getAttribute("data-title") || "";
      ensureLibraryIndex().then(() => {
        const hit = matchLibrary(titleCn, titleOrig);
        if (hit) {
          logger_default.info("[hotUpdates] \u5E93\u5185\u547D\u4E2D\uFF0C\u8DF3\u8BE6\u60C5\u9875", hit);
          navigateToDetail(hit);
        } else if (url) {
          ipcRenderer.invoke("app:open-external", url).catch(() => {
          });
        }
      }).catch(() => {
        if (url) ipcRenderer.invoke("app:open-external", url).catch(() => {
        });
      });
    });
    resetEl.addEventListener("click", () => {
      resetBlocked();
      refreshReset();
      render();
    });
    const toggle = () => {
      const open = panel.classList.toggle("open");
      if (open && !loadedBg) {
        loadedBg = true;
        loadBg();
      }
      if (open) {
        ensureLibraryIndex().then(() => {
          try {
            markInLibrary(panel);
          } catch {
          }
        }).catch(() => {
        });
      }
      if (open) applyHotTheme();
    };
    tab.addEventListener("click", toggle);
    panel.querySelector("#fntv-hot-close").addEventListener("click", () => {
      panel.classList.remove("open");
    });
    refreshBtn.addEventListener("click", () => {
      if (refreshBtn.disabled) return;
      if (source === "bangumi") loadBg(true);
      else loadTm(true);
    });
    refreshReset();
    applySourceUi();
    ipcRenderer.invoke("settings:get-hot-source").then((s) => {
      hotLabel = s === "douban" ? "\u8C46\u74E3" : "TMDB";
      const tmdbBtn = srcSeg.querySelector('[data-src="tmdb"]');
      if (tmdbBtn) tmdbBtn.textContent = hotLabel;
      if (source !== "bangumi") applySourceUi();
    }).catch(() => {
    });
    async function loadBg(force) {
      body.innerHTML = `<div class="fntv-hot-loading">\u23F3 \u6B63\u5728\u52A0\u8F7D\u2026</div>`;
      refreshBtn.disabled = true;
      refreshBtn.classList.add("loading");
      try {
        const res = await ipcRenderer.invoke("bangumi:calendar", !!force);
        if (!res || !res.ok) {
          body.innerHTML = `<div class="fntv-hot-err">\u83B7\u53D6\u5931\u8D25\uFF1A${escapeHtml(res && res.error || "\u672A\u77E5\u9519\u8BEF")}</div>`;
          return;
        }
        allBg.length = 0;
        for (const it of res.items || []) allBg.push(it);
        updateFoot(res);
        render();
      } catch (e) {
        body.innerHTML = `<div class="fntv-hot-err">\u83B7\u53D6\u5931\u8D25\uFF1A${escapeHtml(String(e && e.message || e))}</div>`;
      } finally {
        refreshBtn.disabled = false;
        refreshBtn.classList.remove("loading");
      }
    }
    async function loadTm(force) {
      body.innerHTML = `<div class="fntv-hot-loading">\u23F3 \u6B63\u5728\u52A0\u8F7D\u2026</div>`;
      refreshBtn.disabled = true;
      refreshBtn.classList.add("loading");
      try {
        const source2 = await ipcRenderer.invoke("settings:get-hot-source").catch(() => "douban");
        const channel = source2 === "tmdb" ? "tmdb:discover" : "douban:discover";
        const res = await ipcRenderer.invoke(channel, !!force);
        if (!res || !res.ok) {
          const base = source2 === "douban" ? "\u8C46\u74E3\u6570\u636E\u83B7\u53D6\u5931\u8D25" : "TMDB \u6570\u636E\u83B7\u53D6\u5931\u8D25";
          body.innerHTML = `<div class="fntv-hot-err">\u83B7\u53D6\u5931\u8D25\uFF1A${escapeHtml(res && res.error || base)}</div>`;
          return;
        }
        allTm.length = 0;
        for (const it of res.items || []) allTm.push(it);
        updateFoot(res);
        if (!allTm.length) {
          const tip = res.warning || (source2 === "douban" ? "\u8C46\u74E3\u672A\u8FD4\u56DE\u6570\u636E\uFF08\u53EF\u80FD\u7F51\u7EDC\u6CE2\u52A8\uFF0C\u8BF7\u7A0D\u540E\u91CD\u8BD5\uFF09\u3002" : "TMDB \u672A\u8FD4\u56DE\u6570\u636E\uFF08\u53EF\u80FD Key \u65E0\u6548\uFF0C\u6216\u672C\u673A\u7F51\u7EDC\u65E0\u6CD5\u8FDE\u63A5 api.themoviedb.org\uFF1B\u8BF7\u5728\u8BBE\u7F6E\u5F00\u542F\u300C\u514D\u68AF\u5B50\u76F4\u8FDE\u300D\u6216\u8BBE\u7F6E HTTPS_PROXY \u540E\u91CD\u8BD5\uFF0C\u8BE6\u89C1\u65E5\u5FD7 [TMDB\u8BCA\u65AD]\uFF09");
          body.innerHTML = `<div class="fntv-hot-err">${escapeHtml(tip)}</div>`;
          return;
        }
        render();
        if (res.warning) {
          body.insertAdjacentHTML("afterbegin", `<div class="fntv-hot-warn">\u26A0 ${escapeHtml(res.warning)}</div>`);
        }
      } catch (e) {
        body.innerHTML = `<div class="fntv-hot-err">\u83B7\u53D6\u5931\u8D25\uFF1A${escapeHtml(String(e && e.message || e))}</div>`;
      } finally {
        refreshBtn.disabled = false;
        refreshBtn.classList.remove("loading");
      }
    }
  }
  function initHotUpdates() {
    if (!shouldInject()) return;
    if (!isFntvTvPage()) return;
    injectStyle();
    applyDailyVisibility();
    window.addEventListener("fntv:daily-toggle", applyDailyVisibility);
    try {
      const _ps = history.pushState, _rs = history.replaceState;
      history.pushState = function(...a) {
        _ps.apply(this, a);
        syncHomeVisibility();
      };
      history.replaceState = function(...a) {
        _rs.apply(this, a);
        syncHomeVisibility();
      };
      window.addEventListener("popstate", syncHomeVisibility);
      window.addEventListener("hashchange", syncHomeVisibility);
    } catch (e) {
      logger_default.error("[hotUpdates] nav hook err", String(e).substring(0, 60));
    }
    setInterval(syncHomeVisibility, 3e3);
    ensureLibraryIndex().catch(() => {
    });
    try {
      let lastThemeCheck = 0;
      const themeMo = new MutationObserver(() => {
        const now = Date.now();
        if (now - lastThemeCheck < 250) return;
        lastThemeCheck = now;
        applyHotTheme();
      });
      const observePage = () => {
        const el = document.querySelector(".fnos-tv-page");
        if (el) themeMo.observe(el, { attributes: true, attributeFilter: ["class", "style"] });
      };
      themeMo.observe(document.documentElement, { attributes: true, attributeFilter: ["class", "style"] });
      themeMo.observe(document.body, { attributes: true, attributeFilter: ["class", "style"] });
      observePage();
      if (!document.querySelector(".fnos-tv-page")) {
        const iv = setInterval(() => {
          if (document.querySelector(".fnos-tv-page")) {
            clearInterval(iv);
            observePage();
          }
        }, 1e3);
        setTimeout(() => clearInterval(iv), 15e3);
      }
      applyHotTheme();
    } catch (e) {
      logger_default.error("[hotUpdates] theme observer err", String(e).substring(0, 60));
    }
    logger_default.info("[hotUpdates] \u70ED\u95E8\u5267\u66F4\u65B0\u6D6E\u5C42\uFF08\u5BAB\u706F\u7248\uFF0CBangumi/TMDB \u53CC\u6E90\uFF09\u5DF2\u6302\u8F7D");
  }
  registerHook("onReady" /* OnReady */, initHotUpdates);

  // src/preload/plugins/embyWall/carousel/href.ts
  var _seasonHrefCache = /* @__PURE__ */ new Map();
  async function resolveSeasonHref(show) {
    const kind = show && show.mediaType === "movie" ? "movie" : "tv";
    const fallback = "/v/" + kind + "/" + show.id;
    const id = String(show.id || "");
    if (!id) return fallback;
    const cached = _seasonHrefCache.get(id);
    if (cached) return cached;
    try {
      const { ipcRenderer: ipcRenderer2 } = (init_electron(), __toCommonJS(electron_exports));
      const r = await ipcRenderer2.invoke("media:season-guid", id);
      if (r && r.ok && r.guid) {
        const href = "/v/" + kind + "/season/" + r.guid;
        log("[lc-772] More -> \u4E09\u7EA7\u5B63\u9875", href);
        _seasonHrefCache.set(id, href);
        return href;
      }
      log("[lc-772] More -> \u65E0\u5B63\u5B50\u7EA7, \u56DE\u9000\u4E8C\u7EA7", fallback, r && r.error ? r.error : "");
    } catch (e) {
      log("[lc-772] More -> \u53D6\u5B63\u5931\u8D25, \u56DE\u9000\u4E8C\u7EA7", String(e).substring(0, 90));
    }
    _seasonHrefCache.set(id, fallback);
    return fallback;
  }

  // src/preload/plugins/embyWall/carousel/styles.ts
  function buildCarouselStyle2(container, wrapper, shows, base, rebuild) {
    const log2 = (...a) => log("[s2]", ...a);
    const imgUrl = (p, w) => {
      if (!p) return "";
      if (p.startsWith("http") || p.startsWith("/v/api/")) return p + (w ? "?w=" + w : "");
      return `${base}/v/api/v1/${p}` + (w ? "?w=" + w : "");
    };
    if (!document.getElementById("fnos-carousel-style2-style")) {
      const st = document.createElement("style");
      st.id = "fnos-carousel-style2-style";
      st.textContent = `
[data-fntv-carousel-style="2"] .fnos-slide-track{position:relative;width:100%;height:100%}
[data-fntv-carousel-style="2"] .fnos-slide-item{
  position:absolute;inset:0;border-radius:24px;overflow:hidden;
  opacity:0;visibility:hidden;
  transition:opacity .9s cubic-bezier(.4,0,.2,1),transform .9s cubic-bezier(.4,0,.2,1),visibility .9s;
  transform:translateX(80px) scale(1.05);z-index:1;will-change:transform,opacity;
}
[data-fntv-carousel-style="2"] .fnos-slide-item.active{
  opacity:1;visibility:visible;transform:translateX(0) scale(1);z-index:2;
  transition:opacity 1.1s cubic-bezier(.22,1,.36,1),transform 1.1s cubic-bezier(.22,1,.36,1),visibility 1.1s;
}
[data-fntv-carousel-style="2"] .fnos-slide-item.exit-left{
  opacity:0;visibility:visible;transform:translateX(-60px) scale(.97);z-index:1;
  transition:opacity .8s cubic-bezier(.55,0,.1,1),transform .8s cubic-bezier(.55,0,.1,1),visibility .8s;
}
[data-fntv-carousel-style="2"] .fnos-slide-item.pre-enter{opacity:0;visibility:hidden;transform:translateX(100px) scale(1.08);z-index:0}
[data-fntv-carousel-style="2"] .fnos-slide-bg{position:absolute;inset:0;background-size:cover;background-position:center 25%;transform:scale(1.08);transition:transform 2.5s cubic-bezier(.25,.8,.25,1)}
[data-fntv-carousel-style="2"] .fnos-slide-item.active .fnos-slide-bg{transform:scale(1)}
[data-fntv-carousel-style="2"] .fnos-slide-bg::after{content:'';position:absolute;inset:0;background:linear-gradient(to top,rgba(0,0,0,.95) 0%,rgba(0,0,0,.7) 25%,rgba(0,0,0,.3) 55%,rgba(0,0,0,.1) 75%,rgba(0,0,0,.02) 100%)}
[data-fntv-carousel-style="2"] .fnos-slide-content{position:relative;z-index:3;height:100%;display:flex;flex-direction:column;justify-content:flex-end;padding:2rem 2.5rem 3.6rem;color:#fff}
[data-fntv-carousel-style="2"] .fnos-slide-meta{font-size:.75rem;letter-spacing:2px;color:#d4b48c;margin-bottom:.5rem;text-transform:uppercase;opacity:0;transform:translateY(20px);transition:opacity .7s ease .5s,transform .7s cubic-bezier(.22,1,.36,1) .5s}
[data-fntv-carousel-style="2"] .fnos-slide-title{font-size:3.3rem;font-weight:900;letter-spacing:1px;line-height:1.15;word-break:break-word;margin-bottom:.6rem;background:var(--fnos-hero-title-grad);-webkit-background-clip:text;background-clip:text;color:transparent;-webkit-text-fill-color:transparent;filter:var(--fnos-hero-title-glow);opacity:0;transform:translateY(25px);transition:opacity .7s ease .65s,transform .7s cubic-bezier(.22,1,.36,1) .65s}
[data-fntv-carousel-style="2"] .fnos-slide-title--logo{background:none;-webkit-background-clip:border-box;background-clip:border-box;-webkit-text-fill-color:initial;color:#fff;filter:none;display:flex;align-items:flex-end;margin-bottom:.4rem}
[data-fntv-carousel-style="2"] .fnos-slide-title-logo-img{max-height:130px;max-width:62%;width:auto;height:auto;display:block;object-fit:contain;filter:drop-shadow(0 4px 18px rgba(0,0,0,.7))}
[data-fntv-carousel-style="2"] .fnos-slide-desc{font-size:1rem;color:rgba(232,221,208,.72);line-height:1.6;text-shadow:0 2px 8px rgba(0,0,0,.7);max-width:600px;margin-bottom:1.5rem;opacity:0;transform:translateY(25px);transition:opacity .7s ease .8s,transform .7s cubic-bezier(.22,1,.36,1) .8s}
[data-fntv-carousel-style="2"] .fnos-slide-actions{display:flex;gap:.8rem;flex-wrap:wrap;opacity:0;transform:translateY(20px);transition:opacity .7s ease .95s,transform .7s cubic-bezier(.22,1,.36,1) .95s}
[data-fntv-carousel-style="2"] .fnos-slide-item.active .fnos-slide-meta{opacity:1;transform:translateY(0)}
[data-fntv-carousel-style="2"] .fnos-slide-item.active .fnos-slide-title{opacity:1;transform:translateY(0)}
[data-fntv-carousel-style="2"] .fnos-slide-item.active .fnos-slide-desc{opacity:1;transform:translateY(0)}
[data-fntv-carousel-style="2"] .fnos-slide-item.active .fnos-slide-actions{opacity:1;transform:translateY(0)}
[data-fntv-carousel-style="2"] .fnos-s2-play{
  padding:.85rem 1.8rem;border-radius:50px;font-weight:600;font-size:.95rem;cursor:pointer;
  letter-spacing:1px;transition:all .3s ease;border:none;display:inline-flex;align-items:center;gap:.5rem;white-space:nowrap;
  background:linear-gradient(135deg,#f0b85c,#d49a3a);color:#1a120a;
  box-shadow:none;
}
[data-fntv-carousel-style="2"] .fnos-s2-play:hover{background:linear-gradient(135deg,#f7c66e,#dfa844);transform:translateY(-2px);box-shadow:0 8px 20px rgba(212,160,76,.35)}
[data-fntv-carousel-style="2"] .fnos-s2-detail{
  padding:.85rem 1.8rem;border-radius:50px;font-weight:600;font-size:.95rem;cursor:pointer;
  letter-spacing:1px;transition:all .3s ease;border:1.5px solid rgba(210,180,140,.7);display:inline-flex;align-items:center;gap:.5rem;white-space:nowrap;
  background:rgba(20,15,10,.6);color:#f0e3ce;backdrop-filter:blur(8px);-webkit-backdrop-filter:blur(8px);
}
[data-fntv-carousel-style="2"] .fnos-s2-detail:hover{background:rgba(184,155,106,.25);border-color:#e3c08a;color:#fff7e8;transform:translateY(-2px)}
[data-fntv-carousel-style="2"] .fnos-s2-play:active,.fnos-s2-detail:active{transform:translateY(0) scale(.97)}
[data-fntv-carousel-style="2"] .fnos-s2-detail.is-loading{opacity:.6;pointer-events:none}
[data-fntv-carousel-style="2"] .fnos-s2-play.is-loading{opacity:.6;pointer-events:none}  /* [lc-900] PLAY \u8D70\u4E8C\u7EA7\u8DEF\u7531\u52A0\u8F7D\u6001 */
[data-fntv-carousel-style="2"] .fnos-slider-footer{position:absolute;left:0;right:0;bottom:0;z-index:7;width:100%;box-sizing:border-box;display:flex;align-items:center;gap:1.2rem;padding:0 2.5rem 14px}
[data-fntv-carousel-style="2"] .fnos-progress-bar{flex:1;height:4px;background:rgba(255,255,255,.12);border-radius:4px;overflow:hidden;cursor:pointer;position:relative}
[data-fntv-carousel-style="2"] .fnos-progress-fill{height:100%;background:linear-gradient(90deg,#d4a04c,#f0b85c);border-radius:4px;width:0%;transform-origin:left center;transition:width .15s linear;box-shadow:0 0 10px rgba(240,184,92,.5)}
@keyframes fnos-progress-retract{0%{transform:scaleX(1)}100%{transform:scaleX(0)}}
[data-fntv-carousel-style="2"] .fnos-progress-retract{animation:fnos-progress-retract .7s cubic-bezier(.16,1,.3,1) both}
[data-fntv-carousel-style="2"] .fnos-dots{display:flex;gap:8px;align-items:center;flex:0 0 auto}
[data-fntv-carousel-style="2"] .fnos-dot{width:8px;height:8px;border-radius:50%;background:rgba(160,140,110,.4);border:1px solid rgba(255,255,255,.3);cursor:pointer;transition:all .35s cubic-bezier(.22,1,.36,1)}
[data-fntv-carousel-style="2"] .fnos-dot.active{background:#f0b85c;transform:scale(1.4);box-shadow:0 0 10px rgba(240,184,92,.6);border-color:#fff}
[data-fntv-carousel-style="2"] .fnos-carousel-frame{position:absolute;inset:0;border-radius:24px;pointer-events:none;z-index:6;box-shadow:inset 0 0 0 1px rgba(255,255,255,.12);-webkit-mask-image:radial-gradient(130% 100% at 50% 112%,#000 48%,transparent 100%);mask-image:radial-gradient(130% 100% at 50% 112%,#000 48%,transparent 100%)}
@media (max-width:800px){
  [data-fntv-carousel-style="2"] .fnos-slide-title{font-size:2.2rem}
  [data-fntv-carousel-style="2"] .fnos-slide-desc{font-size:.85rem;max-width:90%}
  [data-fntv-carousel-style="2"] .fnos-slide-content{padding:1.5rem 1.5rem 3.2rem}
  [data-fntv-carousel-style="2"] .fnos-slide-title-logo-img{max-height:84px;max-width:75%}
}
@media (prefers-reduced-motion: reduce){
  [data-fntv-carousel-style="2"] .fnos-slide-item,[data-fntv-carousel-style="2"] .fnos-slide-item.exit-left{transition:opacity .2s ease}
  [data-fntv-carousel-style="2"] .fnos-slide-item.active,[data-fntv-carousel-style="2"] .fnos-slide-item.exit-left,[data-fntv-carousel-style="2"] .fnos-slide-item.pre-enter{transform:none}
  [data-fntv-carousel-style="2"] .fnos-slide-meta,[data-fntv-carousel-style="2"] .fnos-slide-title,[data-fntv-carousel-style="2"] .fnos-slide-desc,[data-fntv-carousel-style="2"] .fnos-slide-actions{transition:opacity .2s ease;transform:none}
  [data-fntv-carousel-style="2"] .fnos-s2-play,[data-fntv-carousel-style="2"] .fnos-s2-detail{transition:background-color .15s ease}
  [data-fntv-carousel-style="2"] .fnos-s2-play:hover,[data-fntv-carousel-style="2"] .fnos-s2-detail:hover{transform:none}
}
`;
      (document.head || document.documentElement).appendChild(st);
    }
    container.style.width = "100%";
    container.style.height = "";
    container.style.minHeight = "0";
    container.style.maxHeight = "calc(100vh - 380px)";
    container.style.border = "none";
    container.style.boxShadow = "0 26px 60px -12px rgba(0,0,0,.55)";
    container.style.aspectRatio = "16 / 9";
    container.style.margin = "0";
    container.style.background = "transparent";
    const frame = document.createElement("div");
    frame.className = "fnos-carousel-frame";
    container.appendChild(frame);
    const accents = [
      { border: "#6eb5ff", text: "#eaf4ff" },
      { border: "#d69b6a", text: "#fcead8" },
      { border: "#b08fe0", text: "#f0e6ff" },
      { border: "#5fb0a8", text: "#e0fcf7" },
      { border: "#e08585", text: "#ffe8e8" }
    ];
    const track = document.createElement("div");
    track.className = "fnos-slide-track";
    container.appendChild(track);
    const slides = [];
    const dotsEls = [];
    shows.forEach((show, i) => {
      const accent = accents[i % accents.length];
      const slide = document.createElement("div");
      slide.className = "fnos-slide-item" + (i === 0 ? " active" : " pre-enter");
      slide.setAttribute("data-index", String(i));
      const slideBg = document.createElement("div");
      slideBg.className = "fnos-slide-bg";
      slideBg.style.backgroundImage = `linear-gradient(160deg, ${accent.border}55, #0b1219)`;
      slide.appendChild(slideBg);
      const content = document.createElement("div");
      content.className = "fnos-slide-content";
      const genreArr = show.genres || [];
      const meta = (genreArr[0] || "").toUpperCase();
      content.innerHTML = '<div class="fnos-slide-meta"></div><div class="fnos-slide-title"></div><div class="fnos-slide-desc"></div><div class="fnos-slide-actions"><button class="fnos-s2-play" type="button">\u5F00\u59CB\u64AD\u653E</button><button class="fnos-s2-detail" type="button">\u66F4\u591A\u8BE6\u60C5</button></div>';
      const titleEl = content.querySelector(".fnos-slide-title");
      content.querySelector(".fnos-slide-meta").textContent = meta;
      content.querySelector(".fnos-slide-meta").style.display = meta ? "" : "none";
      titleEl.textContent = show.title || "";
      content.querySelector(".fnos-slide-desc").textContent = show.desc || "";
      slide.appendChild(content);
      resolveShowLogo(show, base).then((src) => {
        if (!src) return;
        titleEl.textContent = "";
        titleEl.classList.add("fnos-slide-title--logo");
        const logoImg = document.createElement("img");
        logoImg.className = "fnos-slide-title-logo-img";
        logoImg.alt = show.title || "";
        logoImg.src = src;
        titleEl.appendChild(logoImg);
      });
      track.appendChild(slide);
      slides.push(slide);
      applyCarouselBackdrop(show, slideBg, base);
      const playBtn = content.querySelector(".fnos-s2-play");
      const detailBtn = content.querySelector(".fnos-s2-detail");
      const spaNav = (href) => {
        history.pushState({}, "", href);
        window.dispatchEvent(new PopStateEvent("popstate"));
        setTimeout(() => {
          const backBtn = !!document.querySelector('button[aria-label="\u8FD4\u56DE"]');
          const seasonRendered = !!document.querySelector('[data-id="details"]') || !!document.querySelector(".fnos-season-2col") || !!document.querySelector('a[href*="/v/person/"]');
          if (!backBtn && !seasonRendered) location.href = href;
        }, 600);
      };
      if (playBtn) playBtn.addEventListener("click", () => {
        playBtn.classList.add("is-loading");
        resolveSeasonHref(show).then((href) => {
          playBtn.classList.remove("is-loading");
          spaNav(href);
        });
      });
      if (detailBtn) detailBtn.addEventListener("click", () => {
        detailBtn.classList.add("is-loading");
        resolveSeasonHref(show).then((href) => {
          detailBtn.classList.remove("is-loading");
          spaNav(href);
        });
      });
    });
    const footer = document.createElement("div");
    footer.className = "fnos-slider-footer";
    const progressBar = document.createElement("div");
    progressBar.className = "fnos-progress-bar";
    const progressFill = document.createElement("div");
    progressFill.className = "fnos-progress-fill";
    progressBar.appendChild(progressFill);
    const dots = document.createElement("div");
    dots.className = "fnos-dots";
    slides.forEach((_, i) => {
      const d = document.createElement("span");
      d.className = "fnos-dot" + (i === 0 ? " active" : "");
      d.setAttribute("data-index", String(i));
      dots.appendChild(d);
      dotsEls.push(d);
    });
    footer.appendChild(progressBar);
    footer.appendChild(dots);
    container.appendChild(footer);
    let currentIndex = 0;
    let autoTimer = null;
    let progressInterval = null;
    let progress = 0;
    let isPaused = false;
    let retracting = false;
    let pendingStart = false;
    const AUTO_DELAY = 6e3;
    const updateSlides = () => {
      slides.forEach((slide, idx) => {
        slide.classList.remove("active", "exit-left", "pre-enter");
        if (idx === currentIndex) slide.classList.add("active");
        else if (idx < currentIndex || currentIndex === 0 && idx === slides.length - 1) slide.classList.add("exit-left");
        else slide.classList.add("pre-enter");
      });
      dotsEls.forEach((d, idx) => d.classList.toggle("active", idx === currentIndex));
    };
    const goTo = (idx) => {
      let n = idx;
      if (n < 0) n = slides.length - 1;
      if (n >= slides.length) n = 0;
      currentIndex = n;
      updateSlides();
      if (!isPaused) startProgress();
    };
    const nextSlide = () => goTo(currentIndex + 1);
    const prevSlide = () => goTo(currentIndex - 1);
    const playRetract = () => {
      retracting = true;
      progressFill.style.transition = "none";
      progressFill.style.transform = "scaleX(1)";
      progressFill.style.width = "100%";
      void progressFill.offsetWidth;
      progressFill.classList.add("fnos-progress-retract");
    };
    progressFill.addEventListener("animationend", () => {
      if (!progressFill.classList.contains("fnos-progress-retract")) return;
      progressFill.classList.remove("fnos-progress-retract");
      retracting = false;
      progressFill.style.transition = "none";
      progressFill.style.transform = "scaleX(1)";
      progressFill.style.width = "0%";
      void progressFill.offsetWidth;
      progressFill.style.transition = "width .1s linear";
      if (pendingStart) {
        pendingStart = false;
        startProgress();
      }
    });
    const startProgress = () => {
      if (retracting) {
        pendingStart = true;
        return;
      }
      if (progressInterval) clearInterval(progressInterval);
      progressFill.classList.remove("fnos-progress-retract");
      progress = 0;
      progressFill.style.transition = "none";
      progressFill.style.transform = "scaleX(1)";
      progressFill.style.width = "0%";
      void progressFill.offsetWidth;
      progressFill.style.transition = "width .1s linear";
      const stepTime = 50;
      const increment = 100 / (AUTO_DELAY / stepTime);
      progressInterval = window.setInterval(() => {
        if (isPaused) return;
        progress += increment;
        if (progress >= 100) {
          progress = 100;
          progressFill.style.width = "100%";
          if (progressInterval) {
            clearInterval(progressInterval);
            progressInterval = null;
          }
          playRetract();
          nextSlide();
        } else {
          progressFill.style.width = progress + "%";
        }
      }, stepTime);
    };
    const startAuto = () => {
      if (autoTimer) {
        clearInterval(autoTimer);
        autoTimer = null;
      }
      startProgress();
    };
    const stopAuto = () => {
      if (autoTimer) {
        clearInterval(autoTimer);
        autoTimer = null;
      }
      if (progressInterval) {
        clearInterval(progressInterval);
        progressInterval = null;
      }
    };
    dotsEls.forEach((d) => {
      d.addEventListener("click", () => {
        const idx = parseInt(d.getAttribute("data-index") || "0", 10);
        goTo(idx);
        if (!isPaused) {
          stopAuto();
          startAuto();
        }
      });
    });
    progressBar.addEventListener("click", (e) => {
      const rect = progressBar.getBoundingClientRect();
      const percent = (e.clientX - rect.left) / rect.width;
      const targetIdx = Math.floor(percent * slides.length);
      goTo(Math.min(Math.max(targetIdx, 0), slides.length - 1));
      if (!isPaused) {
        stopAuto();
        startAuto();
      }
    });
    container.addEventListener("mouseenter", () => {
      isPaused = true;
      stopAuto();
    });
    container.addEventListener("mouseleave", () => {
      isPaused = false;
      startAuto();
    });
    let touchX = 0;
    container.addEventListener("touchstart", (e) => {
      touchX = e.changedTouches[0].screenX;
      isPaused = true;
      stopAuto();
    }, { passive: true });
    container.addEventListener("touchend", (e) => {
      const diff = touchX - e.changedTouches[0].screenX;
      if (Math.abs(diff) > 40) {
        if (diff > 0) nextSlide();
        else prevSlide();
      }
      isPaused = false;
      startAuto();
    }, { passive: true });
    const keyHandler = (e) => {
      if (!document.body.contains(container)) {
        window.removeEventListener("keydown", keyHandler);
        return;
      }
      const rect = container.getBoundingClientRect();
      if (rect.top >= window.innerHeight || rect.bottom <= 0) return;
      if (e.key === "ArrowRight") {
        nextSlide();
        if (!isPaused) {
          stopAuto();
          startAuto();
        }
      } else if (e.key === "ArrowLeft") {
        prevSlide();
        if (!isPaused) {
          stopAuto();
          startAuto();
        }
      }
    };
    window.addEventListener("keydown", keyHandler);
    updateSlides();
    startAuto();
    const visHandler = () => {
      if (document.hidden) {
        isPaused = true;
        stopAuto();
      } else {
        isPaused = false;
        startAuto();
      }
    };
    document.addEventListener("visibilitychange", visHandler);
    S.carouselCleanup = () => {
      stopAuto();
      window.removeEventListener("keydown", keyHandler);
      document.removeEventListener("visibilitychange", visHandler);
      log2("cleanup: style2 timers & listeners destroyed");
    };
    S.carouselResume = () => {
      if (!document.body.contains(container)) return;
      window.addEventListener("keydown", keyHandler);
      document.addEventListener("visibilitychange", visHandler);
      startAuto();
    };
    log2("\u6837\u5F0F2 \u8F6E\u64AD\u6CE8\u5165\u5B8C\u6210, slides=", slides.length);
  }
  function buildCarouselStyle3(container, wrapper, shows, base, rebuild) {
    const log3 = (...a) => log("[s3]", ...a);
    const imgUrl = (p, w) => {
      if (!p) return "";
      if (p.startsWith("http") || p.startsWith("/v/api/")) return p + (w ? "?w=" + w : "");
      return `${base}/v/api/v1/${p}` + (w ? "?w=" + w : "");
    };
    if (!document.getElementById("fnos-carousel-style3-style")) {
      const st = document.createElement("style");
      st.id = "fnos-carousel-style3-style";
      st.textContent = `
[data-fntv-carousel-style="3"] .fntv-s3-stack{position:relative;width:100%;height:100%;perspective:1600px;perspective-origin:50% 40%}
[data-fntv-carousel-style="3"] .fntv-s3-card{
  position:absolute;inset:0;border-radius:24px;overflow:hidden;
  box-shadow:none;
  transition:transform .85s cubic-bezier(.22,1,.36,1),opacity .7s cubic-bezier(.4,0,.2,1),filter .7s ease;
  opacity:0;transform:translateY(80px) scale(.85) rotateX(8deg);transform-origin:center bottom;
  z-index:1;will-change:transform,opacity,filter;
  border:1px solid rgba(255,255,255,.1);background:#1e1b17;cursor:pointer;
}
[data-fntv-carousel-style="3"] .fntv-s3-card.active{
  opacity:1;transform:translateY(0) scale(1) rotateX(0deg);z-index:10;filter:brightness(1);
  box-shadow:none;
  transition:transform .9s cubic-bezier(.22,1,.36,1),opacity .7s ease,filter .7s ease;
}
[data-fntv-carousel-style="3"] .fntv-s3-card.prev{opacity:0;transform:translateX(-40px) scale(.92);z-index:7;filter:blur(2px) brightness(.6);pointer-events:none}
[data-fntv-carousel-style="3"] .fntv-s3-card.next{opacity:0;transform:translateX(40px) scale(.92);z-index:7;filter:blur(2px) brightness(.6);pointer-events:none}
[data-fntv-carousel-style="3"] .fntv-s3-card.behind1{opacity:.4;transform:translateY(-48px) scale(.9) rotateX(-5deg);transform-origin:center top;z-index:5;filter:blur(1.5px) brightness(.65)}
[data-fntv-carousel-style="3"] .fntv-s3-card.behind2{opacity:.3;transform:translateY(-82px) scale(.83) rotateX(-7deg);transform-origin:center top;z-index:4;filter:blur(2px) brightness(.55)}
[data-fntv-carousel-style="3"] .fntv-s3-card.deep{opacity:.2;transform:translateY(-110px) scale(.78) rotateX(-9deg);transform-origin:center top;z-index:3;filter:blur(2.5px) brightness(.45);pointer-events:none}
[data-fntv-carousel-style="3"] .fntv-s3-card.behind{opacity:0;transform:translateY(-120px) scale(.7);z-index:1;pointer-events:none}
[data-fntv-carousel-style="3"] .fntv-s3-bg{width:100%;height:100%;background-size:cover;background-position:center;position:relative;display:flex;align-items:flex-end;padding:2rem;transform:scale(1.08);transition:transform 2.2s cubic-bezier(.25,.8,.25,1)}
[data-fntv-carousel-style="3"] .fntv-s3-card.active .fntv-s3-bg{transform:scale(1)}
[data-fntv-carousel-style="3"] .fntv-s3-bg::before{content:'';position:absolute;inset:0;background:linear-gradient(to top,rgba(0,0,0,.92) 0%,rgba(0,0,0,.5) 40%,rgba(0,0,0,.15) 70%,rgba(0,0,0,.03) 100%)}
[data-fntv-carousel-style="3"] .fntv-s3-info h3.fntv-s3-title--logo{background:none;-webkit-background-clip:border-box;background-clip:border-box;-webkit-text-fill-color:initial;color:#fff;filter:none;display:block;margin-bottom:.4rem;line-height:1.1}
[data-fntv-carousel-style="3"] .fntv-s3-title-logo-img{max-height:100px;max-width:64%;width:auto;height:auto;display:block;object-fit:contain;filter:drop-shadow(0 4px 18px rgba(0,0,0,.7))}
[data-fntv-carousel-style="3"] .fntv-s3-info{position:absolute;left:0;right:0;bottom:0;z-index:3;color:#fff;padding:2rem 2rem 3rem;box-sizing:border-box}
[data-fntv-carousel-style="3"] .fntv-s3-info .meta{font-size:.72rem;letter-spacing:2px;color:#d4b48c;margin-bottom:.4rem;text-transform:uppercase;opacity:0;transform:translateY(18px);transition:opacity .6s ease .45s,transform .6s cubic-bezier(.22,1,.36,1) .45s}
[data-fntv-carousel-style="3"] .fntv-s3-info h3{font-size:2rem;font-weight:700;letter-spacing:1px;margin-bottom:.4rem;line-height:1.15;word-break:break-word;background:var(--fnos-hero-title-grad);-webkit-background-clip:text;background-clip:text;color:transparent;-webkit-text-fill-color:transparent;filter:var(--fnos-hero-title-glow);opacity:0;transform:translateY(22px);transition:opacity .6s ease .55s,transform .6s cubic-bezier(.22,1,.36,1) .55s}
[data-fntv-carousel-style="3"] .fntv-s3-info .desc{font-size:.95rem;color:#e2d7c5;line-height:1.55;text-shadow:0 2px 8px rgba(0,0,0,.7);max-width:520px;margin-bottom:1rem;opacity:0;transform:translateY(22px);transition:opacity .6s ease .65s,transform .6s cubic-bezier(.22,1,.36,1) .65s}
[data-fntv-carousel-style="3"] .fntv-s3-actions{display:flex;gap:.7rem;flex-wrap:wrap;opacity:0;transform:translateY(18px);transition:opacity .6s ease .75s,transform .6s cubic-bezier(.22,1,.36,1) .75s}
[data-fntv-carousel-style="3"] .fntv-s3-card.active .fntv-s3-info .meta{opacity:1;transform:translateY(0)}
[data-fntv-carousel-style="3"] .fntv-s3-card.active .fntv-s3-info h3{opacity:1;transform:translateY(0)}
[data-fntv-carousel-style="3"] .fntv-s3-card.active .fntv-s3-info .desc{opacity:1;transform:translateY(0)}
[data-fntv-carousel-style="3"] .fntv-s3-card.active .fntv-s3-actions{opacity:1;transform:translateY(0)}
[data-fntv-carousel-style="3"] .fntv-s3-play{padding:.8rem 1.6rem;border-radius:50px;font-weight:600;font-size:.9rem;cursor:pointer;letter-spacing:.8px;transition:all .3s ease;border:none;display:inline-flex;align-items:center;gap:.4rem;white-space:nowrap;background:linear-gradient(135deg,#f0b85c,#d49a3a);color:#1a120a;box-shadow:0 6px 18px rgba(212,160,76,.4)}
[data-fntv-carousel-style="3"] .fntv-s3-play:hover{background:linear-gradient(135deg,#f7c66e,#dfa844);transform:translateY(-2px);box-shadow:0 10px 24px rgba(212,160,76,.55)}
[data-fntv-carousel-style="3"] .fntv-s3-detail{padding:.8rem 1.6rem;border-radius:50px;font-weight:600;font-size:.9rem;cursor:pointer;letter-spacing:.8px;transition:all .3s ease;border:1.5px solid rgba(210,180,140,.7);display:inline-flex;align-items:center;gap:.4rem;white-space:nowrap;background:rgba(20,15,10,.6);color:#f0e3ce;backdrop-filter:blur(8px);-webkit-backdrop-filter:blur(8px)}
[data-fntv-carousel-style="3"] .fntv-s3-detail:hover{background:rgba(184,155,106,.25);border-color:#e3c08a;color:#fff7e8;transform:translateY(-2px)}
[data-fntv-carousel-style="3"] .fntv-s3-play:active,[data-fntv-carousel-style="3"] .fntv-s3-detail:active{transform:translateY(0) scale(.97)}
[data-fntv-carousel-style="3"] .fntv-s3-detail.is-loading{opacity:.6;pointer-events:none}
[data-fntv-carousel-style="3"] .fntv-s3-play.is-loading{opacity:.6;pointer-events:none}  /* [lc-900] PLAY \u8D70\u4E8C\u7EA7\u8DEF\u7531\u52A0\u8F7D\u6001 */
[data-fntv-carousel-style="3"] .fntv-s3-dots{position:absolute;left:0;right:0;bottom:14px;z-index:11;display:flex;justify-content:center;gap:10px}
[data-fntv-carousel-style="3"] .fntv-s3-dot{width:8px;height:8px;border-radius:50%;background:rgba(160,140,110,.4);border:1px solid rgba(255,255,255,.3);cursor:pointer;transition:all .35s cubic-bezier(.22,1,.36,1)}
[data-fntv-carousel-style="3"] .fntv-s3-dot.active{background:#f0b85c;transform:scale(1.4);box-shadow:0 0 10px rgba(240,184,92,.6);border-color:#fff}
/* [lc-811] .fntv-s3-hint \u5DF2\u5F03\u7528(\u5E95\u90E8"\u81EA\u52A8\u8F6E\u64AD\u4E2D"\u63D0\u793A\u79FB\u9664) */
@media (max-width:800px){
  [data-fntv-carousel-style="3"] .fntv-s3-info{padding:1.5rem 1.5rem 2.4rem}
  [data-fntv-carousel-style="3"] .fntv-s3-info h3{font-size:1.5rem}
  [data-fntv-carousel-style="3"] .fntv-s3-info .desc{font-size:.85rem}
  [data-fntv-carousel-style="3"] .fntv-s3-title-logo-img{max-height:84px}
  [data-fntv-carousel-style="3"] .fntv-s3-bg{padding:1.5rem}
}
@media (max-width:500px){
  [data-fntv-carousel-style="3"] .fntv-s3-info{padding:1.2rem 1.2rem 2rem}
  [data-fntv-carousel-style="3"] .fntv-s3-info h3{font-size:1.3rem}
  [data-fntv-carousel-style="3"] .fntv-s3-title-logo-img{max-height:64px}
  [data-fntv-carousel-style="3"] .fntv-s3-actions{flex-direction:column;align-items:flex-start}
  [data-fntv-carousel-style="3"] .fntv-s3-play,[data-fntv-carousel-style="3"] .fntv-s3-detail{padding:.6rem 1.2rem;font-size:.8rem}
}
@media (prefers-reduced-motion: reduce){
  [data-fntv-carousel-style="3"] .fntv-s3-card{transition:opacity .2s ease}
  [data-fntv-carousel-style="3"] .fntv-s3-card.active,[data-fntv-carousel-style="3"] .fntv-s3-card.prev,[data-fntv-carousel-style="3"] .fntv-s3-card.next,[data-fntv-carousel-style="3"] .fntv-s3-card.behind1,[data-fntv-carousel-style="3"] .fntv-s3-card.behind2,[data-fntv-carousel-style="3"] .fntv-s3-card.deep,[data-fntv-carousel-style="3"] .fntv-s3-card.behind{transform:none}
  [data-fntv-carousel-style="3"] .fntv-s3-info .meta,[data-fntv-carousel-style="3"] .fntv-s3-info h3,[data-fntv-carousel-style="3"] .fntv-s3-info .desc,[data-fntv-carousel-style="3"] .fntv-s3-actions{transition:opacity .2s ease;transform:none}
  [data-fntv-carousel-style="3"] .fntv-s3-play,[data-fntv-carousel-style="3"] .fntv-s3-detail{transition:background-color .15s ease}
  [data-fntv-carousel-style="3"] .fntv-s3-play:hover,[data-fntv-carousel-style="3"] .fntv-s3-detail:hover{transform:none}
}
`;
      (document.head || document.documentElement).appendChild(st);
    }
    wrapper.style.cssText = "display:block;padding:0 44px;margin-top:0;margin-bottom:0";
    container.style.width = "100%";
    container.style.height = "";
    container.style.minHeight = "0";
    container.style.maxHeight = "calc(100vh - 380px)";
    container.style.border = "none";
    container.style.boxShadow = "0 26px 60px -12px rgba(0,0,0,.55)";
    container.style.aspectRatio = "16 / 9";
    container.style.margin = "0";
    container.style.background = "transparent";
    container.style.overflow = "visible";
    const accents = ["#6eb5ff", "#d69b6a", "#b08fe0", "#5fb0a8", "#e08585"];
    const stack = document.createElement("div");
    stack.className = "fntv-s3-stack";
    container.appendChild(stack);
    const cards = [];
    const dotsEls = [];
    shows.forEach((show, i) => {
      const accent = accents[i % accents.length];
      const card = document.createElement("div");
      card.className = "fntv-s3-card" + (i === 0 ? " active" : " behind");
      card.setAttribute("data-index", String(i));
      const bg = document.createElement("div");
      bg.className = "fntv-s3-bg";
      bg.style.backgroundImage = `linear-gradient(160deg, ${accent}55, #0b1219)`;
      card.appendChild(bg);
      const genreArr = show.genres || [];
      const info = document.createElement("div");
      info.className = "fntv-s3-info";
      const meta = (genreArr[0] || "").toUpperCase();
      info.innerHTML = '<div class="meta"></div><h3></h3><div class="desc"></div><div class="fntv-s3-actions"><button class="fntv-s3-play" type="button">\u5F00\u59CB\u64AD\u653E</button><button class="fntv-s3-detail" type="button">\u66F4\u591A\u8BE6\u60C5</button></div>';
      info.querySelector(".meta").textContent = meta;
      info.querySelector(".meta").style.display = meta ? "" : "none";
      const titleEl = info.querySelector("h3");
      titleEl.textContent = show.title || "";
      info.querySelector(".desc").textContent = show.desc || "";
      card.appendChild(info);
      resolveShowLogo(show, base).then((src) => {
        if (!src) return;
        titleEl.textContent = "";
        titleEl.classList.add("fntv-s3-title--logo");
        const logoImg = document.createElement("img");
        logoImg.className = "fntv-s3-title-logo-img";
        logoImg.alt = show.title || "";
        logoImg.src = src;
        titleEl.appendChild(logoImg);
      });
      applyCarouselBackdrop(show, bg, base);
      const playBtn = info.querySelector(".fntv-s3-play");
      const detailBtn = info.querySelector(".fntv-s3-detail");
      const spaNav = (href) => {
        history.pushState({}, "", href);
        window.dispatchEvent(new PopStateEvent("popstate"));
        setTimeout(() => {
          const backBtn = !!document.querySelector('button[aria-label="\u8FD4\u56DE"]');
          const seasonRendered = !!document.querySelector('[data-id="details"]') || !!document.querySelector(".fnos-season-2col") || !!document.querySelector('a[href*="/v/person/"]');
          if (!backBtn && !seasonRendered) location.href = href;
        }, 600);
      };
      if (playBtn) playBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        playBtn.classList.add("is-loading");
        resolveSeasonHref(show).then((href) => {
          playBtn.classList.remove("is-loading");
          spaNav(href);
        });
      });
      if (detailBtn) detailBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        detailBtn.classList.add("is-loading");
        resolveSeasonHref(show).then((href) => {
          detailBtn.classList.remove("is-loading");
          spaNav(href);
        });
      });
      stack.appendChild(card);
      cards.push(card);
    });
    const dotsRow = document.createElement("div");
    dotsRow.className = "fntv-s3-dots";
    cards.forEach((_, i) => {
      const d = document.createElement("span");
      d.className = "fntv-s3-dot" + (i === 0 ? " active" : "");
      d.setAttribute("data-index", String(i));
      dotsRow.appendChild(d);
      dotsEls.push(d);
    });
    stack.appendChild(dotsRow);
    let currentIndex = 0;
    let autoTimer = null;
    const AUTO_DELAY = 4500;
    const updatePositions = () => {
      const n = cards.length;
      cards.forEach((card, idx) => {
        card.classList.remove("active", "prev", "next", "behind", "behind1", "behind2", "deep");
        const diff = (idx - currentIndex + n) % n;
        if (diff === 0) card.classList.add("active");
        else if (diff === n - 1) card.classList.add("prev");
        else if (diff === 1) card.classList.add("next");
        else if (diff === 2) card.classList.add("behind1");
        else if (diff === 3) card.classList.add("behind2");
        else card.classList.add("deep");
      });
      dotsEls.forEach((d, idx) => d.classList.toggle("active", idx === currentIndex));
    };
    const goTo = (idx) => {
      let n = idx;
      if (n < 0) n = cards.length - 1;
      if (n >= cards.length) n = 0;
      currentIndex = n;
      updatePositions();
    };
    const resetAuto = () => {
      if (autoTimer) clearInterval(autoTimer);
      autoTimer = window.setInterval(() => {
        if (!document.body.contains(container)) {
          if (autoTimer) {
            clearInterval(autoTimer);
            autoTimer = null;
          }
          return;
        }
        currentIndex = (currentIndex + 1) % cards.length;
        updatePositions();
      }, AUTO_DELAY);
    };
    const stopAuto = () => {
      if (autoTimer) {
        clearInterval(autoTimer);
        autoTimer = null;
      }
    };
    dotsEls.forEach((d) => {
      d.addEventListener("click", () => {
        goTo(parseInt(d.getAttribute("data-index") || "0", 10));
        resetAuto();
      });
    });
    let touchX = 0;
    container.addEventListener("touchstart", (e) => {
      touchX = e.changedTouches[0].screenX;
      stopAuto();
    }, { passive: true });
    container.addEventListener("touchend", (e) => {
      const diff = touchX - e.changedTouches[0].screenX;
      if (Math.abs(diff) > 40) {
        if (diff > 0) goTo(currentIndex + 1);
        else goTo(currentIndex - 1);
      }
      resetAuto();
    }, { passive: true });
    const keyHandler = (e) => {
      if (!document.body.contains(container)) {
        window.removeEventListener("keydown", keyHandler);
        return;
      }
      const rect = container.getBoundingClientRect();
      if (rect.top >= window.innerHeight || rect.bottom <= 0) return;
      if (e.key === "ArrowRight") {
        goTo(currentIndex + 1);
        resetAuto();
      } else if (e.key === "ArrowLeft") {
        goTo(currentIndex - 1);
        resetAuto();
      }
    };
    window.addEventListener("keydown", keyHandler);
    updatePositions();
    resetAuto();
    const visHandler = () => {
      if (document.hidden) stopAuto();
      else resetAuto();
    };
    document.addEventListener("visibilitychange", visHandler);
    S.carouselCleanup = () => {
      stopAuto();
      window.removeEventListener("keydown", keyHandler);
      document.removeEventListener("visibilitychange", visHandler);
      log3("cleanup: style3 timer & listeners destroyed");
    };
    S.carouselResume = () => {
      if (!document.body.contains(container)) return;
      window.addEventListener("keydown", keyHandler);
      document.addEventListener("visibilitychange", visHandler);
      resetAuto();
    };
    log3("\u6837\u5F0F3 \u5806\u53E0\u5361\u7247\u8F6E\u64AD\u6CE8\u5165\u5B8C\u6210, cards=", cards.length);
  }
  function ensureStyle4Css() {
    if (document.getElementById("fnos-carousel-style4-style")) return;
    const st = document.createElement("style");
    st.id = "fnos-carousel-style4-style";
    st.textContent = `
[data-fntv-carousel-style="4"]{background:transparent;overflow:hidden;border-radius:24px;perspective:1700px}
[data-fntv-carousel-style="4"] .fntv-s4-track{position:absolute;inset:0;display:flex;align-items:center;justify-content:center;transform-style:preserve-3d;transition:transform .9s cubic-bezier(.22,1,.36,1)}
[data-fntv-carousel-style="4"] .fntv-s4-card{
  position:absolute;left:7%;top:4%;width:86%;height:92%;
  border-radius:22px;overflow:hidden;
  box-shadow:0 30px 60px rgba(0,0,0,.42);
  transition:transform .85s cubic-bezier(.22,1,.36,1),opacity .7s ease,filter .7s ease,box-shadow .7s ease,visibility .7s;
  opacity:0;visibility:hidden;will-change:transform,opacity,filter;
  transform:scale(.82) translateX(42px) rotateY(10deg);
  border:1px solid rgba(255,255,255,.07);background:#1e1b17;cursor:pointer;
}
[data-fntv-carousel-style="4"] .fntv-s4-card.active{opacity:1;visibility:visible;transform:scale(1) translateX(0) rotateY(0deg);z-index:10;box-shadow:0 34px 80px rgba(0,0,0,.5)}
[data-fntv-carousel-style="4"] .fntv-s4-card.prev{opacity:.5;visibility:visible;transform:scale(.8) translateX(-72%) rotateY(30deg);z-index:5;filter:blur(1.5px) brightness(.82)}
[data-fntv-carousel-style="4"] .fntv-s4-card.next{opacity:.5;visibility:visible;transform:scale(.8) translateX(72%) rotateY(-30deg);z-index:5;filter:blur(1.5px) brightness(.82)}
[data-fntv-carousel-style="4"] .fntv-s4-card.far-left,[data-fntv-carousel-style="4"] .fntv-s4-card.far-right{opacity:0;visibility:hidden;transform:scale(.55) translateX(135%) rotateY(38deg);z-index:1}
[data-fntv-carousel-style="4"] .fntv-s4-bg{width:100%;height:100%;background-size:cover;background-position:center;position:relative;display:flex;align-items:flex-end;padding:2rem;transform:scale(1.08);transition:transform 3.6s cubic-bezier(.2,.7,.2,1)}
[data-fntv-carousel-style="4"] .fntv-s4-card.active .fntv-s4-bg{transform:scale(1)}
[data-fntv-carousel-style="4"] .fntv-s4-bg::before{content:'';position:absolute;inset:0;background:linear-gradient(to top,rgba(0,0,0,.95) 0%,rgba(0,0,0,.5) 40%,rgba(0,0,0,.1) 70%,rgba(0,0,0,.02) 100%)}
[data-fntv-carousel-style="4"] .fntv-s4-info h3.fntv-s4-title--logo{background:none;-webkit-background-clip:border-box;background-clip:border-box;-webkit-text-fill-color:initial;color:#fff;filter:none;display:block;margin-bottom:.4rem;line-height:1.1}
[data-fntv-carousel-style="4"] .fntv-s4-title-logo-img{max-height:100px;max-width:64%;width:auto;height:auto;display:block;object-fit:contain;filter:drop-shadow(0 4px 18px rgba(0,0,0,.7))}
[data-fntv-carousel-style="4"] .fntv-s4-info{position:absolute;left:0;right:0;bottom:0;z-index:3;color:#fff;padding:2rem 2rem 3rem;box-sizing:border-box}
[data-fntv-carousel-style="4"] .fntv-s4-info .meta{font-size:.72rem;letter-spacing:2px;color:#d4b48c;margin-bottom:.4rem;text-transform:uppercase}
[data-fntv-carousel-style="4"] .fntv-s4-info h3{font-size:2rem;font-weight:700;letter-spacing:1px;margin-bottom:.4rem;line-height:1.15;word-break:break-word;background:var(--fnos-hero-title-grad);-webkit-background-clip:text;background-clip:text;color:transparent;-webkit-text-fill-color:transparent;filter:var(--fnos-hero-title-glow)}
[data-fntv-carousel-style="4"] .fntv-s4-info .desc{font-size:.95rem;color:#e2d7c5;line-height:1.55;text-shadow:0 2px 8px rgba(0,0,0,.7);max-width:520px;margin-bottom:1rem}
/* [lc-855] \u6587\u5B57\u9010\u7EA7\u4E0A\u6D6E(\u82F9\u679C\u5F0F\u9519\u5CF0\u5165\u573A): \u5143\u7D20\u57FA\u6001\u5FAE\u4E0B\u79FB+\u900F\u660E, active \u65F6\u4F9D\u6B21\u5F52\u4F4D */
[data-fntv-carousel-style="4"] .fntv-s4-info .meta,[data-fntv-carousel-style="4"] .fntv-s4-info h3,[data-fntv-carousel-style="4"] .fntv-s4-info .desc,[data-fntv-carousel-style="4"] .fntv-s4-actions{opacity:0;transform:translateY(20px);transition:opacity .6s ease,transform .75s cubic-bezier(.22,1,.36,1)}
[data-fntv-carousel-style="4"] .fntv-s4-card.active .fntv-s4-info .meta{opacity:1;transform:translateY(0);transition-delay:.18s}
[data-fntv-carousel-style="4"] .fntv-s4-card.active .fntv-s4-info h3{opacity:1;transform:translateY(0);transition-delay:.26s}
[data-fntv-carousel-style="4"] .fntv-s4-card.active .fntv-s4-info .desc{opacity:1;transform:translateY(0);transition-delay:.34s}
[data-fntv-carousel-style="4"] .fntv-s4-card.active .fntv-s4-actions{opacity:1;transform:translateY(0);transition-delay:.42s}
[data-fntv-carousel-style="4"] .fntv-s4-actions{display:flex;gap:.7rem;flex-wrap:wrap}
[data-fntv-carousel-style="4"] .fntv-s4-play{padding:.8rem 1.6rem;border-radius:50px;font-weight:600;font-size:.9rem;cursor:pointer;letter-spacing:.8px;transition:all .3s ease;border:none;display:inline-flex;align-items:center;gap:.4rem;white-space:nowrap;background:linear-gradient(135deg,#f0b85c,#d49a3a);color:#1a120a;box-shadow:0 6px 18px rgba(212,160,76,.4)}
[data-fntv-carousel-style="4"] .fntv-s4-play:hover{background:linear-gradient(135deg,#f7c66e,#dfa844);transform:translateY(-2px);box-shadow:0 10px 24px rgba(212,160,76,.55)}
[data-fntv-carousel-style="4"] .fntv-s4-detail{padding:.8rem 1.6rem;border-radius:50px;font-weight:600;font-size:.9rem;cursor:pointer;letter-spacing:.8px;transition:all .3s ease;border:1.5px solid rgba(210,180,140,.7);display:inline-flex;align-items:center;gap:.4rem;white-space:nowrap;background:rgba(20,15,10,.6);color:#f0e3ce;backdrop-filter:blur(8px);-webkit-backdrop-filter:blur(8px)}
[data-fntv-carousel-style="4"] .fntv-s4-detail:hover{background:rgba(184,155,106,.25);border-color:#e3c08a;color:#fff7e8;transform:translateY(-2px)}
[data-fntv-carousel-style="4"] .fntv-s4-play:active,[data-fntv-carousel-style="4"] .fntv-s4-detail:active{transform:translateY(0) scale(.97)}
[data-fntv-carousel-style="4"] .fntv-s4-detail.is-loading{opacity:.6;pointer-events:none}
[data-fntv-carousel-style="4"] .fntv-s4-play.is-loading{opacity:.6;pointer-events:none}  /* [lc-900] PLAY \u8D70\u4E8C\u7EA7\u8DEF\u7531\u52A0\u8F7D\u6001 */
[data-fntv-carousel-style="4"] .fntv-s4-dots{position:absolute;left:9%;right:9%;bottom:44px;z-index:12;display:flex;justify-content:center;gap:9px}
[data-fntv-carousel-style="4"] .fntv-s4-dot{width:7px;height:7px;border-radius:99px;background:rgba(160,140,110,.45);cursor:pointer;transition:width .45s cubic-bezier(.22,1,.36,1),background-color .4s ease,box-shadow .4s ease}
[data-fntv-carousel-style="4"] .fntv-s4-dot.active{background:#f0b85c;width:24px;box-shadow:0 0 12px rgba(240,184,92,.5)}
/* [lc-829] \u5DE6\u53F3\u5207\u6362\uFF1A\u6D77\u62A5\u4E24\u4FA7\u7A7A\u767D\u5904\u7684\u6D45\u8272 \u5927\u4E8E\u53F7/\u5C0F\u4E8E\u53F7 \u6309\u94AE */
[data-fntv-carousel-style="4"] .fntv-s4-nav{position:absolute;top:50%;transform:translateY(-50%);z-index:14;cursor:pointer;border:none;background:transparent;padding:0;display:flex;align-items:center;justify-content:center;width:46px;height:72px;border-radius:16px;font-size:2.4rem;font-weight:700;line-height:1;font-family:system-ui,sans-serif;user-select:none;-webkit-user-select:none;color:var(--fntv-s4-nav-color,rgba(255,255,255,.5));text-shadow:0 2px 10px rgba(0,0,0,.45);transition:color .25s ease,background-color .25s ease,transform .25s ease;opacity:.55}
[data-fntv-carousel-style="4"] .fntv-s4-nav:hover{opacity:1;color:var(--fntv-s4-nav-color-hover,#fff);background:rgba(255,255,255,.08)}
[data-fntv-carousel-style="4"] .fntv-s4-nav:active{transform:translateY(-50%) scale(.92)}
[data-fntv-carousel-style="4"] .fntv-s4-nav.prev{left:3%}
[data-fntv-carousel-style="4"] .fntv-s4-nav.next{right:3%}
@media (max-width:800px){
  [data-fntv-carousel-style="4"] .fntv-s4-info{padding:1.5rem 1.5rem 2.4rem}
  [data-fntv-carousel-style="4"] .fntv-s4-info h3{font-size:1.5rem}
  [data-fntv-carousel-style="4"] .fntv-s4-info .desc{font-size:.85rem}
  [data-fntv-carousel-style="4"] .fntv-s4-title-logo-img{max-height:84px}
  [data-fntv-carousel-style="4"] .fntv-s4-bg{padding:1.5rem}
}
@media (max-width:500px){
  [data-fntv-carousel-style="4"] .fntv-s4-info{padding:1.2rem 1.2rem 2rem}
  [data-fntv-carousel-style="4"] .fntv-s4-info h3{font-size:1.3rem}
  [data-fntv-carousel-style="4"] .fntv-s4-title-logo-img{max-height:64px}
  [data-fntv-carousel-style="4"] .fntv-s4-actions{flex-direction:column;align-items:flex-start}
  [data-fntv-carousel-style="4"] .fntv-s4-play,[data-fntv-carousel-style="4"] .fntv-s4-detail{padding:.6rem 1.2rem;font-size:.8rem}
}
@media (prefers-reduced-motion: reduce){
  [data-fntv-carousel-style="4"] .fntv-s4-card{transition:opacity .2s ease}
  [data-fntv-carousel-style="4"] .fntv-s4-card.active,[data-fntv-carousel-style="4"] .fntv-s4-card.prev,[data-fntv-carousel-style="4"] .fntv-s4-card.next,[data-fntv-carousel-style="4"] .fntv-s4-card.far-left,[data-fntv-carousel-style="4"] .fntv-s4-card.far-right{transform:none}
  [data-fntv-carousel-style="4"] .fntv-s4-card.prev,[data-fntv-carousel-style="4"] .fntv-s4-card.next,[data-fntv-carousel-style="4"] .fntv-s4-card.far-left,[data-fntv-carousel-style="4"] .fntv-s4-card.far-right{opacity:0}
  [data-fntv-carousel-style="4"] .fntv-s4-bg{transform:none!important;transition:none}
  [data-fntv-carousel-style="4"] .fntv-s4-info .meta,[data-fntv-carousel-style="4"] .fntv-s4-info h3,[data-fntv-carousel-style="4"] .fntv-s4-info .desc,[data-fntv-carousel-style="4"] .fntv-s4-actions{opacity:1!important;transform:none!important;transition:none}
  [data-fntv-carousel-style="4"] .fntv-s4-play,[data-fntv-carousel-style="4"] .fntv-s4-detail{transition:background-color .15s ease}
  [data-fntv-carousel-style="4"] .fntv-s4-play:hover,[data-fntv-carousel-style="4"] .fntv-s4-detail:hover{transform:none}
}
`;
    (document.head || document.documentElement).appendChild(st);
  }
  function buildCarouselStyle4(container, wrapper, shows, base, rebuild) {
    const log4 = (...a) => log("[s4]", ...a);
    const imgUrl = (p, w) => {
      if (!p) return "";
      if (p.startsWith("http") || p.startsWith("/v/api/")) return p + (w ? "?w=" + w : "");
      return `${base}/v/api/v1/${p}` + (w ? "?w=" + w : "");
    };
    ensureStyle4Css();
    wrapper.style.cssText = "display:block;padding:0;margin:0";
    container.style.width = "100%";
    container.style.height = "";
    container.style.minHeight = "0";
    container.style.maxHeight = "calc(100vh - 380px)";
    container.style.aspectRatio = "16 / 9";
    container.style.margin = "0";
    container.style.overflow = "hidden";
    container.style.perspective = "1600px";
    const accents = ["#6eb5ff", "#d69b6a", "#b08fe0", "#5fb0a8", "#e08585"];
    const track = document.createElement("div");
    track.className = "fntv-s4-track";
    container.appendChild(track);
    const cards = [];
    const dotsEls = [];
    shows.forEach((show, i) => {
      const accent = accents[i % accents.length];
      const card = document.createElement("div");
      card.className = "fntv-s4-card" + (i === 0 ? " active" : "");
      card.setAttribute("data-index", String(i));
      const bg = document.createElement("div");
      bg.className = "fntv-s4-bg";
      bg.style.backgroundImage = `linear-gradient(160deg, ${accent}55, #0b1219)`;
      card.appendChild(bg);
      const genreArr = show.genres || [];
      const info = document.createElement("div");
      info.className = "fntv-s4-info";
      const meta = (genreArr[0] || "").toUpperCase();
      info.innerHTML = '<div class="meta"></div><h3></h3><div class="desc"></div><div class="fntv-s4-actions"><button class="fntv-s4-play" type="button">\u5F00\u59CB\u64AD\u653E</button><button class="fntv-s4-detail" type="button">\u66F4\u591A\u8BE6\u60C5</button></div>';
      info.querySelector(".meta").textContent = meta;
      info.querySelector(".meta").style.display = meta ? "" : "none";
      const titleEl = info.querySelector("h3");
      titleEl.textContent = show.title || "";
      info.querySelector(".desc").textContent = show.desc || "";
      card.appendChild(info);
      resolveShowLogo(show, base).then((src) => {
        if (!src) return;
        titleEl.textContent = "";
        titleEl.classList.add("fntv-s4-title--logo");
        const logoImg = document.createElement("img");
        logoImg.className = "fntv-s4-title-logo-img";
        logoImg.alt = show.title || "";
        logoImg.src = src;
        titleEl.appendChild(logoImg);
      });
      applyCarouselBackdrop(show, bg, base);
      const playBtn = info.querySelector(".fntv-s4-play");
      const detailBtn = info.querySelector(".fntv-s4-detail");
      const spaNav = (href) => {
        history.pushState({}, "", href);
        window.dispatchEvent(new PopStateEvent("popstate"));
        setTimeout(() => {
          const backBtn = !!document.querySelector('button[aria-label="\u8FD4\u56DE"]');
          const seasonRendered = !!document.querySelector('[data-id="details"]') || !!document.querySelector(".fnos-season-2col") || !!document.querySelector('a[href*="/v/person/"]');
          if (!backBtn && !seasonRendered) location.href = href;
        }, 600);
      };
      if (playBtn) playBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        playBtn.classList.add("is-loading");
        resolveSeasonHref(show).then((href) => {
          playBtn.classList.remove("is-loading");
          spaNav(href);
        });
      });
      if (detailBtn) detailBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        detailBtn.classList.add("is-loading");
        resolveSeasonHref(show).then((href) => {
          detailBtn.classList.remove("is-loading");
          spaNav(href);
        });
      });
      track.appendChild(card);
      cards.push(card);
    });
    const dotsRow = document.createElement("div");
    dotsRow.className = "fntv-s4-dots";
    cards.forEach((_, i) => {
      const d = document.createElement("span");
      d.className = "fntv-s4-dot" + (i === 0 ? " active" : "");
      d.setAttribute("data-index", String(i));
      dotsRow.appendChild(d);
      dotsEls.push(d);
    });
    container.appendChild(dotsRow);
    let currentIndex = 0;
    let autoTimer = null;
    const AUTO_DELAY = 5e3;
    const updatePositions = () => {
      const n = cards.length;
      cards.forEach((card, idx) => {
        card.classList.remove("active", "prev", "next", "far-left", "far-right");
        let diff = idx - currentIndex;
        if (diff < 0) diff += n;
        if (diff === 0) card.classList.add("active");
        else if (diff === 1) card.classList.add("next");
        else if (diff === n - 1) card.classList.add("prev");
        else if (diff > 1 && diff < n / 2) card.classList.add("far-right");
        else card.classList.add("far-left");
      });
      dotsEls.forEach((d, idx) => d.classList.toggle("active", idx === currentIndex));
    };
    const goTo = (idx) => {
      let n = idx;
      if (n < 0) n = cards.length - 1;
      if (n >= cards.length) n = 0;
      currentIndex = n;
      updatePositions();
    };
    const resetAuto = () => {
      if (autoTimer) clearInterval(autoTimer);
      autoTimer = window.setInterval(() => {
        if (!document.body.contains(container)) {
          if (autoTimer) {
            clearInterval(autoTimer);
            autoTimer = null;
          }
          return;
        }
        currentIndex = (currentIndex + 1) % cards.length;
        updatePositions();
      }, AUTO_DELAY);
    };
    const stopAuto = () => {
      if (autoTimer) {
        clearInterval(autoTimer);
        autoTimer = null;
      }
    };
    dotsEls.forEach((d) => {
      d.addEventListener("click", () => {
        goTo(parseInt(d.getAttribute("data-index") || "0", 10));
        resetAuto();
      });
    });
    const isDarkS4 = getEffectiveDark();
    container.style.setProperty("--fntv-s4-nav-color", isDarkS4 ? "rgba(255,255,255,.5)" : "rgba(60,48,36,.5)");
    container.style.setProperty("--fntv-s4-nav-color-hover", isDarkS4 ? "#fff" : "#3a2e20");
    const mkNav = (dir, glyph) => {
      const b = document.createElement("button");
      b.type = "button";
      b.className = "fntv-s4-nav " + dir;
      b.textContent = glyph;
      b.setAttribute("aria-label", dir === "prev" ? "\u4E0A\u4E00\u5F20" : "\u4E0B\u4E00\u5F20");
      b.addEventListener("click", (e) => {
        e.stopPropagation();
        goTo(currentIndex + (dir === "prev" ? -1 : 1));
        resetAuto();
      });
      return b;
    };
    const navPrev = mkNav("prev", "\u2039");
    const navNext = mkNav("next", "\u203A");
    container.appendChild(navPrev);
    container.appendChild(navNext);
    let touchX = 0;
    container.addEventListener("touchstart", (e) => {
      touchX = e.changedTouches[0].screenX;
      stopAuto();
    }, { passive: true });
    container.addEventListener("touchend", (e) => {
      const diff = touchX - e.changedTouches[0].screenX;
      if (Math.abs(diff) > 40) {
        if (diff > 0) goTo(currentIndex + 1);
        else goTo(currentIndex - 1);
      }
      resetAuto();
    }, { passive: true });
    const keyHandler = (e) => {
      if (!document.body.contains(container)) {
        window.removeEventListener("keydown", keyHandler);
        return;
      }
      const rect = container.getBoundingClientRect();
      if (rect.top >= window.innerHeight || rect.bottom <= 0) return;
      if (e.key === "ArrowRight") {
        goTo(currentIndex + 1);
        resetAuto();
      } else if (e.key === "ArrowLeft") {
        goTo(currentIndex - 1);
        resetAuto();
      }
    };
    window.addEventListener("keydown", keyHandler);
    updatePositions();
    resetAuto();
    const visHandler = () => {
      if (document.hidden) stopAuto();
      else resetAuto();
    };
    document.addEventListener("visibilitychange", visHandler);
    S.carouselCleanup = () => {
      stopAuto();
      window.removeEventListener("keydown", keyHandler);
      document.removeEventListener("visibilitychange", visHandler);
      log4("cleanup: style4 timer & listeners destroyed");
    };
    S.carouselResume = () => {
      if (!document.body.contains(container)) return;
      window.addEventListener("keydown", keyHandler);
      document.addEventListener("visibilitychange", visHandler);
      resetAuto();
    };
    log4("\u6837\u5F0F4 3D\u65CB\u8F6C\u6728\u9A6C\u8F6E\u64AD\u6CE8\u5165\u5B8C\u6210, cards=", cards.length);
  }

  // src/preload/plugins/embyWall/carousel/progress.ts
  function buildLoadingPlaceholder(target) {
    if (!document.getElementById("fnos-ph-style")) {
      const st = document.createElement("style");
      st.id = "fnos-ph-style";
      st.textContent = `
@keyframes fnos-ph-shimmer{0%{transform:translateX(-120%)}100%{transform:translateX(120%)}}
.fnos-ph-skel{position:relative;overflow:hidden;background:var(--fnos-skel-bg)}
.fnos-ph-skel::after{content:'';position:absolute;inset:0;background:linear-gradient(90deg,transparent,var(--fnos-skel-shine),transparent);transform:translateX(-120%);animation:fnos-ph-shimmer 1.5s infinite}
/* [lc-621] \u5B9E\u65F6\u8FDB\u5EA6\u6A21\u62DF\u5668\u6837\u5F0F(\u7528\u6237\u53C2\u8003) \u2014 \u6E10\u53D8\u8FDB\u5EA6\u6761 + \u5927\u767E\u5206\u6BD4 + \u72B6\u6001\u6587\u5B57, \u65E0 emoji */
.fnos-ph-track{width:280px;height:8px;border-radius:99px;background:rgba(255,255,255,.14);overflow:hidden;position:relative}
.fnos-ph-fill{height:100%;width:0%;border-radius:99px;background:linear-gradient(90deg,#8f6fe8,#c9a7f0);transition:width .25s ease}
.fnos-ph-percent{font-size:30px;font-weight:700;color:rgba(240,236,255,.98);font-variant-numeric:tabular-nums;letter-spacing:.5px;line-height:1}
.fnos-ph-status{font-size:12.5px;color:rgba(225,218,245,.85);padding:4px 14px;border-radius:30px;background:rgba(255,255,255,.09);font-weight:600;letter-spacing:.5px;transition:background .15s}
/* [lc-805] \u6837\u5F0F2 \u9AA8\u67B6: \u4E0E\u6837\u5F0F2 \u8F6E\u64AD\u89C6\u89C9\u4E00\u81F4(\u6EE1\u94FA\u6697\u5E95 + \u5E95\u90E8\u5185\u5BB9\u5360\u4F4D + \u5E95\u90E8\u8FDB\u5EA6\u6761/\u6307\u793A\u70B9) */
.fntv-ph-s2-overlay{position:absolute;inset:0;background:linear-gradient(to top,rgba(0,0,0,.92) 0%,rgba(0,0,0,.62) 26%,rgba(0,0,0,.28) 56%,rgba(0,0,0,.08) 76%,rgba(0,0,0,.02) 100%);z-index:1;pointer-events:none}
.fntv-ph-s2-content{position:absolute;left:0;right:0;bottom:0;z-index:3;display:flex;flex-direction:column;justify-content:flex-end;padding:2rem 2.5rem 4.6rem;gap:.7rem;box-sizing:border-box}
.fntv-ph-s2-meta{width:96px;height:12px;border-radius:6px}
.fntv-ph-s2-title{width:48%;height:48px;border-radius:12px}
.fntv-ph-s2-desc{width:62%;height:12px;border-radius:6px}
.fntv-ph-s2-desc.s2{width:42%}
.fntv-ph-s2-actions{display:flex;gap:.8rem;margin-top:.7rem}
.fntv-ph-s2-btn{width:124px;height:44px;border-radius:50px}
.fntv-ph-s2-footer{position:absolute;left:0;right:0;bottom:0;z-index:7;width:100%;box-sizing:border-box;display:flex;align-items:center;gap:1.2rem;padding:0 2.5rem 16px}
.fntv-ph-s2-status{font-size:12.5px;color:rgba(232,221,208,.82);letter-spacing:.5px;flex:0 0 auto;white-space:nowrap}
.fntv-ph-s2-pct{font-size:12.5px;color:rgba(240,184,92,.95);letter-spacing:.5px;flex:0 0 auto;font-variant-numeric:tabular-nums;font-weight:700}
.fntv-ph-s2-pbar{flex:1;height:4px;background:rgba(255,255,255,.12);border-radius:4px;overflow:hidden;position:relative}
.fntv-ph-s2-pfill{height:100%;width:0%;border-radius:4px;background:linear-gradient(90deg,#d4a04c,#f0b85c);transition:width .25s ease;box-shadow:0 0 10px rgba(240,184,92,.5)}
.fntv-ph-s2-dots{display:flex;gap:8px;align-items:center;flex:0 0 auto}
.fntv-ph-s2-dot{width:8px;height:8px;border-radius:50%;background:rgba(160,140,110,.4);border:1px solid rgba(255,255,255,.3)}
.fntv-ph-s2-dot.active{background:#f0b85c;transform:scale(1.4);box-shadow:0 0 10px rgba(240,184,92,.6);border-color:#fff}
/* [lc-815] \u6D45\u8272\u6A21\u5F0F\u9AA8\u67B6(\u9002\u914D fnOS \u6D45\u8272\u4E3B\u9898): \u7EDF\u4E00\u6D45\u8272\u8BBE\u8BA1, \u590D\u7528 .fnos-ph-skel \u7684\u6D45\u8272\u5FAE\u5149(var \u968F\u4E3B\u9898\u5207\u6362) */
.fntv-ph-l-overlay{position:absolute;inset:0;background:linear-gradient(to top,rgba(255,255,255,.9) 0%,rgba(255,255,255,.55) 26%,rgba(255,255,255,.18) 58%,rgba(255,255,255,.04) 78%,transparent 100%);z-index:1;pointer-events:none}
.fntv-ph-l-content{position:absolute;left:0;right:0;bottom:0;z-index:3;display:flex;flex-direction:column;justify-content:flex-end;padding:2rem 2.5rem 4.6rem;gap:.7rem;box-sizing:border-box}
.fntv-ph-l-meta{width:96px;height:12px;border-radius:6px;background:#cfd6e2}
.fntv-ph-l-title{width:48%;height:48px;border-radius:12px;background:#c6cedb}
.fntv-ph-l-desc{width:62%;height:12px;border-radius:6px;background:#d2d9e4}
.fntv-ph-l-desc.s2{width:42%}
.fntv-ph-l-actions{display:flex;gap:.8rem;margin-top:.7rem}
.fntv-ph-l-btn{width:124px;height:44px;border-radius:50px;background:#cdd5e1}
.fntv-ph-l-footer{position:absolute;left:0;right:0;bottom:0;z-index:7;width:100%;box-sizing:border-box;display:flex;align-items:center;justify-content:center;gap:1.2rem;padding:0 2.5rem 16px}
.fntv-ph-l-status{font-size:12.5px;color:rgba(96,88,74,.9);letter-spacing:.5px;flex:0 0 auto;white-space:nowrap;font-weight:600}
.fntv-ph-l-pct{font-size:12.5px;color:#c8923a;letter-spacing:.5px;flex:0 0 auto;font-variant-numeric:tabular-nums;font-weight:700}
.fntv-ph-l-pbar{width:280px;max-width:60%;flex:0 0 auto;height:4px;background:rgba(20,30,60,.12);border-radius:4px;overflow:hidden;position:relative}
.fntv-ph-l-pfill{height:100%;width:0%;border-radius:4px;background:linear-gradient(90deg,#d4a04c,#f0b85c);transition:width .25s ease}
.fntv-ph-l-dots{display:flex;gap:8px;align-items:center;flex:0 0 auto}
.fntv-ph-l-dot{width:8px;height:8px;border-radius:50%;background:rgba(120,110,95,.3);border:1px solid rgba(60,50,40,.18)}
.fntv-ph-l-dot.active{background:#e0a24c;transform:scale(1.4);border-color:#fff}
.fntv-ph-l-text{color:#5a5448}
/* [lc-839+] \u6837\u5F0F4 \u9AA8\u67B6\u4E0D\u518D\u81EA\u521B CSS: \u76F4\u63A5\u590D\u7528\u771F\u5B9E\u6837\u5F0F4 \u8F6E\u64AD\u7684 .fntv-s4-* \u7C7B(\u540C\u6B3E DOM \u7ED3\u6784 + \u540C\u6B3E CSS, \u7531 ensureStyle4Css() \u6CE8\u5165),
   \u4EC5\u628A\u771F\u5B9E\u56FE\u7247/\u6587\u5B57\u66FF\u6362\u4E3A shimmer \u5360\u4F4D\u5757, \u5448\u73B0"\u6682\u505C\u6001\u7A7A\u8F6E\u64AD" \u2014\u2014 \u52A0\u8F7D\u5B8C\u89C6\u89C9\u96F6\u8DF3\u53D8\u3002\u6545\u6B64\u5904\u65E0 .fntv-ph-s4-* \u89C4\u5219\u3002 */
/* [lc-841] \u6837\u5F0F4 \u9AA8\u67B6\u6DF1\u6D45\u9002\u914D: \u5360\u4F4D\u6761 / \u6307\u793A\u70B9 / \u8FDB\u5EA6\u6761\u968F\u4E3B\u9898\u5207\u6362 \u2014\u2014 \u7531 container[data-fntv-skel] \u63A7\u5236 */
.fntv-s4-skelbg{position:relative;width:100%;height:100%;overflow:hidden}
.fntv-s4-skel{position:relative;overflow:hidden}
.fntv-s4-skel::after{content:'';position:absolute;inset:0;transform:translateX(-120%);animation:fnos-ph-shimmer 1.5s infinite;pointer-events:none}
[data-fntv-skel="dark"] .fntv-s4-skel{background:rgba(255,255,255,.20)}
[data-fntv-skel="dark"] .fntv-s4-skel::after{background:linear-gradient(90deg,transparent,rgba(255,255,255,.5),transparent)}
[data-fntv-skel="light"] .fntv-s4-skel{background:rgba(60,50,40,.15)}
[data-fntv-skel="light"] .fntv-s4-skel::after{background:linear-gradient(90deg,transparent,rgba(255,255,255,.75),transparent)}
[data-fntv-skel="light"] .fntv-s4-dot{background:rgba(120,110,95,.35);border-color:rgba(60,50,40,.25)}
[data-fntv-skel="light"] .fntv-s4-dot.active{background:#e0a24c;border-color:#fff}
[data-fntv-skel="light"] .fnos-ph-track{background:rgba(60,50,40,.12)}
`;
      (document.head || document.documentElement).appendChild(st);
    }
    target.innerHTML = "";
    target.style.borderTop = "none";
    target.style.boxShadow = "none";
    target.style.marginTop = "0";
    target.style.background = "transparent";
    const wrapper = document.createElement("div");
    wrapper.style.cssText = "padding:0 44px;margin-top:0;margin-bottom:0";
    S.carouselWrapper = wrapper;
    const _cs = (() => {
      const v = parseInt(localStorage.getItem("fnos-carousel-style") || "4", 10);
      return v >= 1 && v <= 4 ? v : 4;
    })();
    const _isDark = getEffectiveDark();
    const container = document.createElement("div");
    container.setAttribute("data-fntv-carousel-style", String(_cs));
    const _blur = "backdrop-filter:blur(24px) saturate(140%);-webkit-backdrop-filter:blur(24px) saturate(140%)";
    if (!_isDark && _cs !== 4) {
      container.style.cssText = `position:relative;overflow:hidden;width:100%;max-height:calc(100vh - 380px);aspect-ratio:16/9;border-radius:24px;background:linear-gradient(160deg,#eef1f6,#dde3ec);${_blur};margin:0 auto;box-shadow:0 18px 50px -14px rgba(40,50,80,.18)`;
    } else if (_cs === 2 || _cs === 3) {
      container.style.cssText = `position:relative;overflow:hidden;width:100%;max-height:calc(100vh - 380px);aspect-ratio:16/9;border-radius:24px;background:linear-gradient(160deg,rgba(120,130,160,.22),#0b1219);${_blur};box-shadow:0 26px 60px -12px rgba(0,0,0,.55)`;
    } else if (_cs === 4) {
      container.style.cssText = `position:relative;overflow:hidden;width:100%;max-height:calc(100vh - 380px);aspect-ratio:16/9;border-radius:24px;background:transparent;margin:0 auto;box-shadow:none`;
    } else {
      container.style.cssText = `position:relative;overflow:hidden;width:100%;max-height:calc(100vh - 380px);aspect-ratio:16/9;border-radius:24px;background:linear-gradient(155deg,rgba(145,115,215,.22),rgba(70,50,120,.34));${_blur};margin:0 auto;box-shadow:none`;
    }
    S.carouselContainer = container;
    let fillEl, percentEl, statusEl;
    if (!_isDark && _cs !== 4) {
      const overlay = document.createElement("div");
      overlay.className = "fntv-ph-l-overlay";
      container.appendChild(overlay);
      const content = document.createElement("div");
      content.className = "fntv-ph-l-content";
      const meta = document.createElement("div");
      meta.className = "fnos-ph-skel fntv-ph-l-meta";
      const title = document.createElement("div");
      title.className = "fnos-ph-skel fntv-ph-l-title";
      const desc1 = document.createElement("div");
      desc1.className = "fnos-ph-skel fntv-ph-l-desc";
      const desc2 = document.createElement("div");
      desc2.className = "fnos-ph-skel fntv-ph-l-desc s2";
      const actions = document.createElement("div");
      actions.className = "fntv-ph-l-actions";
      const btn1 = document.createElement("div");
      btn1.className = "fnos-ph-skel fntv-ph-l-btn";
      const btn2 = document.createElement("div");
      btn2.className = "fnos-ph-skel fntv-ph-l-btn";
      actions.appendChild(btn1);
      actions.appendChild(btn2);
      content.appendChild(meta);
      content.appendChild(title);
      content.appendChild(desc1);
      content.appendChild(desc2);
      content.appendChild(actions);
      container.appendChild(content);
      const footer = document.createElement("div");
      footer.className = "fntv-ph-l-footer";
      statusEl = document.createElement("div");
      statusEl.className = "fntv-ph-l-status fnos-ph-text";
      statusEl.textContent = "\u52A0\u8F7D\u4E2D\u2026";
      percentEl = document.createElement("div");
      percentEl.className = "fntv-ph-l-pct";
      percentEl.textContent = "0%";
      const pbar = document.createElement("div");
      pbar.className = "fntv-ph-l-pbar";
      fillEl = document.createElement("div");
      fillEl.className = "fntv-ph-l-pfill";
      pbar.appendChild(fillEl);
      const dots = document.createElement("div");
      dots.className = "fntv-ph-l-dots";
      for (let i = 0; i < 5; i++) {
        const d = document.createElement("span");
        d.className = "fntv-ph-l-dot" + (i === 0 ? " active" : "");
        dots.appendChild(d);
      }
      footer.appendChild(statusEl);
      footer.appendChild(percentEl);
      footer.appendChild(pbar);
      footer.appendChild(dots);
      container.appendChild(footer);
    } else if (_cs === 2) {
      const overlay = document.createElement("div");
      overlay.className = "fntv-ph-s2-overlay";
      container.appendChild(overlay);
      const content = document.createElement("div");
      content.className = "fntv-ph-s2-content";
      const meta = document.createElement("div");
      meta.className = "fnos-ph-skel fntv-ph-s2-meta";
      const title = document.createElement("div");
      title.className = "fnos-ph-skel fntv-ph-s2-title";
      const desc1 = document.createElement("div");
      desc1.className = "fnos-ph-skel fntv-ph-s2-desc";
      const desc2 = document.createElement("div");
      desc2.className = "fnos-ph-skel fntv-ph-s2-desc s2";
      const actions = document.createElement("div");
      actions.className = "fntv-ph-s2-actions";
      const btn1 = document.createElement("div");
      btn1.className = "fnos-ph-skel fntv-ph-s2-btn";
      const btn2 = document.createElement("div");
      btn2.className = "fnos-ph-skel fntv-ph-s2-btn";
      actions.appendChild(btn1);
      actions.appendChild(btn2);
      content.appendChild(meta);
      content.appendChild(title);
      content.appendChild(desc1);
      content.appendChild(desc2);
      content.appendChild(actions);
      container.appendChild(content);
      const s2BarBox = document.createElement("div");
      s2BarBox.style.cssText = "position:absolute;left:0;right:0;bottom:18px;z-index:7;display:flex;flex-direction:column;align-items:center;gap:8px;pointer-events:none";
      statusEl = document.createElement("div");
      statusEl.className = "fnos-ph-text";
      statusEl.style.cssText = "font-size:12.5px;color:rgba(225,218,245,.85);letter-spacing:.5px;font-weight:600;text-align:center";
      statusEl.textContent = "\u52A0\u8F7D\u4E2D\u2026";
      percentEl = document.createElement("div");
      percentEl.style.cssText = "font-size:13px;font-weight:700;color:rgba(232,221,208,.92);font-variant-numeric:tabular-nums;letter-spacing:.5px";
      percentEl.textContent = "0%";
      const s2Track = document.createElement("div");
      s2Track.className = "fnos-ph-track";
      fillEl = document.createElement("div");
      fillEl.className = "fnos-ph-fill";
      s2Track.appendChild(fillEl);
      s2BarBox.appendChild(statusEl);
      s2BarBox.appendChild(percentEl);
      s2BarBox.appendChild(s2Track);
      container.appendChild(s2BarBox);
    } else if (_cs === 3) {
      const shimmer = document.createElement("div");
      shimmer.className = "fnos-ph-skel";
      shimmer.style.cssText = "position:absolute;inset:0;opacity:.45;z-index:1";
      container.appendChild(shimmer);
      const tip = document.createElement("div");
      tip.className = "fnos-ph-text";
      tip.style.cssText = "position:absolute;inset:0;display:flex;align-items:center;justify-content:center;font-size:15px;color:rgba(232,221,208,.85);letter-spacing:1.2px;font-weight:600;z-index:2";
      tip.textContent = "\u52A0\u8F7D\u4E2D\u2026";
      container.appendChild(tip);
      const s3BarBox = document.createElement("div");
      s3BarBox.style.cssText = "position:absolute;left:0;right:0;bottom:18px;z-index:7;display:flex;flex-direction:column;align-items:center;gap:8px;pointer-events:none";
      percentEl = document.createElement("div");
      percentEl.style.cssText = "font-size:13px;font-weight:700;color:rgba(232,221,208,.92);font-variant-numeric:tabular-nums;letter-spacing:.5px";
      percentEl.textContent = "0%";
      const s3Track = document.createElement("div");
      s3Track.className = "fnos-ph-track";
      fillEl = document.createElement("div");
      fillEl.className = "fnos-ph-fill";
      s3Track.appendChild(fillEl);
      s3BarBox.appendChild(percentEl);
      s3BarBox.appendChild(s3Track);
      container.appendChild(s3BarBox);
      statusEl = tip;
    } else if (_cs === 4) {
      ensureStyle4Css();
      container.setAttribute("data-fntv-skel", _isDark ? "dark" : "light");
      const sk = _isDark ? { tip: "rgba(225,218,245,.85)", pct: "rgba(232,221,208,.92)" } : { tip: "rgba(96,88,74,.92)", pct: "rgba(60,50,40,.92)" };
      const track = document.createElement("div");
      track.className = "fntv-s4-track";
      const mkS4Card = (cls) => {
        const card = document.createElement("div");
        card.className = "fntv-s4-card" + (cls ? " " + cls : "");
        const bg = document.createElement("div");
        bg.className = "fntv-s4-skelbg";
        bg.style.backgroundImage = "none";
        bg.style.background = _isDark ? "#1e1b17" : "#e8f0fe";
        const shine = document.createElement("div");
        shine.className = "fntv-s4-skel";
        shine.style.cssText = "position:absolute;inset:0;opacity:.5;z-index:0";
        bg.appendChild(shine);
        const info = document.createElement("div");
        info.className = "fntv-s4-info";
        info.style.padding = "2rem 2rem 4.5rem";
        const mkBar = (w, h, extra = "") => {
          const b = document.createElement("div");
          b.className = "fntv-s4-skel";
          b.style.cssText = `width:${w};height:${h};border-radius:${h === "11px" ? "6px" : "12px"};margin-bottom:.7rem;${extra}`;
          return b;
        };
        info.appendChild(mkBar("80px", "11px"));
        info.appendChild(mkBar("54%", "38px"));
        info.appendChild(mkBar("64%", "11px"));
        info.appendChild(mkBar("44%", "11px", "margin-bottom:1rem"));
        const acts = document.createElement("div");
        acts.className = "fntv-s4-actions";
        const b1 = document.createElement("div");
        b1.className = "fntv-s4-skel";
        b1.style.cssText = "width:104px;height:38px;border-radius:50px";
        const b2 = document.createElement("div");
        b2.className = "fntv-s4-skel";
        b2.style.cssText = "width:104px;height:38px;border-radius:50px";
        acts.appendChild(b1);
        acts.appendChild(b2);
        info.appendChild(acts);
        card.appendChild(bg);
        card.appendChild(info);
        return card;
      };
      const prevC = mkS4Card("prev");
      const nextC = mkS4Card("next");
      const activeC = mkS4Card("active");
      track.appendChild(prevC);
      track.appendChild(nextC);
      track.appendChild(activeC);
      container.appendChild(track);
      const dots4 = document.createElement("div");
      dots4.className = "fntv-s4-dots";
      for (let i = 0; i < 5; i++) {
        const d = document.createElement("span");
        d.className = "fntv-s4-dot" + (i === 0 ? " active" : "");
        dots4.appendChild(d);
      }
      container.appendChild(dots4);
      const s4BarBox = document.createElement("div");
      s4BarBox.style.cssText = "position:absolute;left:0;right:0;bottom:76px;z-index:20;display:flex;flex-direction:column;align-items:center;gap:6px;pointer-events:none";
      const s4TextRow = document.createElement("div");
      s4TextRow.style.cssText = "display:flex;align-items:baseline;gap:8px;justify-content:center";
      const tip4 = document.createElement("div");
      tip4.className = "fnos-ph-text";
      tip4.style.cssText = "font-size:12.5px;color:" + sk.tip + ";letter-spacing:.5px;font-weight:600";
      tip4.textContent = "\u52A0\u8F7D\u4E2D\u2026";
      percentEl = document.createElement("div");
      percentEl.style.cssText = "font-size:13px;font-weight:700;color:" + sk.pct + ";font-variant-numeric:tabular-nums;letter-spacing:.5px";
      percentEl.textContent = "0%";
      s4TextRow.appendChild(tip4);
      s4TextRow.appendChild(percentEl);
      const s4Track = document.createElement("div");
      s4Track.className = "fnos-ph-track";
      fillEl = document.createElement("div");
      fillEl.className = "fnos-ph-fill";
      s4Track.appendChild(fillEl);
      s4BarBox.appendChild(s4TextRow);
      s4BarBox.appendChild(s4Track);
      container.appendChild(s4BarBox);
      statusEl = tip4;
    } else {
      const deco = (l, t2, r) => {
        const d = document.createElement("div");
        d.style.cssText = `position:absolute;left:${l};top:${t2};width:104px;height:152px;border-radius:14px;background:rgba(255,255,255,.06);border:1px solid rgba(255,255,255,.10);transform:rotate(${r})`;
        return d;
      };
      container.appendChild(deco("6%", "14%", "-7deg"));
      container.appendChild(deco("14%", "26%", "4deg"));
      container.appendChild(deco("22%", "15%", "-2deg"));
      const shimmer = document.createElement("div");
      shimmer.className = "fnos-ph-skel";
      shimmer.style.cssText = "position:absolute;inset:0;opacity:.5;z-index:1";
      container.appendChild(shimmer);
      const center = document.createElement("div");
      center.style.cssText = "position:absolute;inset:0;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:14px;z-index:2";
      percentEl = document.createElement("div");
      percentEl.className = "fnos-ph-percent";
      percentEl.textContent = "0%";
      const trackEl = document.createElement("div");
      trackEl.className = "fnos-ph-track";
      fillEl = document.createElement("div");
      fillEl.className = "fnos-ph-fill";
      trackEl.appendChild(fillEl);
      statusEl = document.createElement("div");
      statusEl.className = "fnos-ph-status";
      statusEl.textContent = "\u52A0\u8F7D\u4E2D";
      const textEl = document.createElement("div");
      textEl.className = "fnos-ph-text";
      textEl.style.cssText = "font-size:15px;color:rgba(240,236,255,.9);letter-spacing:1.2px;font-weight:600";
      textEl.textContent = "\u6B63\u5728\u52A0\u8F7D\u7CBE\u5F69\u5185\u5BB9";
      center.appendChild(percentEl);
      center.appendChild(trackEl);
      center.appendChild(statusEl);
      center.appendChild(textEl);
      container.appendChild(center);
    }
    S.carouselBarFill = fillEl;
    S.carouselPctEl = percentEl;
    S.carouselStatusEl = statusEl;
    S.carouselProgressPct = 0;
    S.diagStuckTicks = 0;
    S.diagStuckSince = 0;
    S.diagStuckLogged = false;
    if (S.carouselProgressTimer) {
      clearInterval(S.carouselProgressTimer);
      S.carouselProgressTimer = null;
    }
    S.carouselProgressTimer = window.setInterval(() => {
      const p = S.carouselProgressPct;
      let inc;
      if (p < 30) inc = 1.4 + Math.random() * 1.2;
      else if (p < 70) inc = 0.9 + Math.random() * 0.9;
      else inc = 0.4 + Math.random() * 0.5;
      S.carouselProgressPct = Math.min(99, p + inc);
      fillEl.style.width = S.carouselProgressPct + "%";
      percentEl.textContent = Math.round(S.carouselProgressPct) + "%";
      if (S.carouselProgressPct >= 99) {
        if (S.diagStuckTicks === 0) S.diagStuckSince = Date.now();
        S.diagStuckTicks++;
        if (S.diagStuckTicks > 125 && !S.diagStuckLogged) {
          S.diagStuckLogged = true;
          const landCnt = (S.apiShows || []).filter((s) => s && s.backdrop && !/poster-|poster\/|\/poster/i.test(s.backdrop)).length;
          const strmCnt = (S.apiShows || []).filter((s) => s && s.strmTag).length;
          clog(`[DIAG][WATCHDOG] \u8F6E\u64AD\u8FDB\u5EA6\u5361\u5728 99% \u5DF2\u8D85 15s\uFF0CcompleteCarouselProgress \u672A\u89E6\u53D1 \u2192 \u8F6E\u64AD\u4E0D\u4F1A\u663E\u793A\u3002 apiShows=${S.apiShows.length} \u6709\u6A2A\u7248backdrop=${landCnt} \u7591\u4F3CSTRM\u9879\u6570=${strmCnt} diagLastShows=${S.diagLastShows.length}`);
        }
      } else {
        S.diagStuckTicks = 0;
      }
    }, 120);
    wrapper.appendChild(container);
    target.appendChild(wrapper);
    S.carouselProgressEl = null;
    S.carouselProgressCount = 0;
    const phTimer = window.setTimeout(() => {
      if (S.apiShows.length === 0 && S.carouselContainer === container && document.body.contains(container)) {
        const txt = container.querySelector(".fnos-ph-text");
        if (txt) txt.textContent = "\u52A0\u8F7D\u8F83\u6162\uFF0C\u8BF7\u786E\u8BA4 NAS \u5DF2\u8FDE\u63A5";
      }
    }, 16e3);
  }
  function buildStrmUnsupportedTip(target) {
    target.innerHTML = "";
    target.style.borderTop = "none";
    target.style.boxShadow = "none";
    target.style.marginTop = "0";
    target.style.background = "transparent";
    const wrapper = document.createElement("div");
    wrapper.style.cssText = "padding:0 44px;margin-top:0;margin-bottom:0";
    S.carouselWrapper = wrapper;
    const container = document.createElement("div");
    container.style.cssText = "position:relative;overflow:hidden;width:100%;max-height:calc(100vh - 380px);aspect-ratio:16/9;border-radius:24px;background:linear-gradient(155deg,rgba(145,115,215,.18),rgba(70,50,120,.30));backdrop-filter:blur(24px) saturate(140%);-webkit-backdrop-filter:blur(24px) saturate(140%);margin:0 auto;box-shadow:none;display:flex;align-items:center;justify-content:center";
    const tip = document.createElement("div");
    tip.style.cssText = "font-size:18px;color:rgba(240,236,255,.92);letter-spacing:1.5px;font-weight:600;text-align:center;padding:0 24px";
    tip.textContent = "\u6682\u672A\u652F\u6301 STRm \u6D77\u62A5";
    const sub = document.createElement("div");
    sub.style.cssText = "font-size:13px;color:rgba(225,218,245,.7);margin-top:10px;letter-spacing:.5px";
    sub.textContent = "\u5F53\u524D\u7247\u5E93\u4EE5\u7F51\u76D8 STRm \u4E3A\u4E3B\uFF0C\u6D77\u62A5\u6682\u65E0\u6CD5\u52A0\u8F7D";
    const col = document.createElement("div");
    col.style.cssText = "display:flex;flex-direction:column;align-items:center;gap:4px";
    col.appendChild(tip);
    col.appendChild(sub);
    container.appendChild(col);
    wrapper.appendChild(container);
    target.appendChild(wrapper);
    clog("[lc-768] \u5DF2\u6E32\u67D3\u300C\u6682\u672A\u652F\u6301 STRm \u6D77\u62A5\u300D\u4E3B\u9875\u63D0\u793A");
  }
  function completeCarouselProgress(onDone, reason) {
    clog("[DIAG] completeCarouselProgress \u89E6\u53D1, reason=", reason || "unknown", "startPct=", Math.round(S.carouselProgressPct), "apiShows=", S.apiShows.length);
    S.diagStuckTicks = 0;
    S.diagStuckLogged = false;
    if (S.carouselProgressTimer) {
      clearInterval(S.carouselProgressTimer);
      S.carouselProgressTimer = null;
    }
    const start = S.carouselProgressPct;
    const totalMs = 600;
    const stepMs = 30;
    const steps = Math.max(1, Math.ceil(totalMs / stepMs));
    let i = 0;
    S.carouselProgressTimer = window.setInterval(() => {
      i++;
      const t2 = i / steps;
      const eased = 1 - Math.pow(1 - t2, 3);
      const pct = Math.min(100, start + (100 - start) * eased);
      S.carouselProgressPct = pct;
      if (S.carouselBarFill) S.carouselBarFill.style.width = pct + "%";
      if (S.carouselPctEl) S.carouselPctEl.textContent = Math.round(pct) + "%";
      if (i >= steps) {
        if (S.carouselProgressTimer) {
          clearInterval(S.carouselProgressTimer);
          S.carouselProgressTimer = null;
        }
        if (S.carouselBarFill) {
          S.carouselBarFill.style.transition = "none";
          S.carouselBarFill.style.width = "100%";
        }
        if (S.carouselPctEl) S.carouselPctEl.textContent = "100%";
        if (S.carouselStatusEl) S.carouselStatusEl.textContent = "\u52A0\u8F7D\u5B8C\u6210";
        window.setTimeout(() => {
          if (onDone) {
            try {
              onDone();
            } catch (e) {
            }
          }
        }, 60);
      }
    }, stepMs);
  }
  function updateCarouselProgress(count) {
    S.carouselProgressCount = count;
  }
  function autoFetchDescs(base, shows, infos) {
    shows.forEach((show, i) => {
      if (show.desc) return;
      setTimeout(async () => {
        var _a, _b, _c;
        try {
          const { ipcRenderer: ipcRenderer2 } = (init_electron(), __toCommonJS(electron_exports));
          const path = `/v/api/v1/item/${show.id}`;
          const authx = await ipcRenderer2.invoke("fnos-gen-authx", path);
          const resp = await fetch(`${base}${path}`, {
            credentials: "include",
            headers: { "Authx": authx }
          });
          const json = await resp.json();
          const desc = (((_a = json == null ? void 0 : json.data) == null ? void 0 : _a.overview) || ((_b = json == null ? void 0 : json.data) == null ? void 0 : _b.tv_overview) || ((_c = json == null ? void 0 : json.data) == null ? void 0 : _c.parent_overview) || "").trim();
          log("desc API:", show.title, desc ? "OK(" + desc.length + ")" : "FAIL", "code=" + (json == null ? void 0 : json.code));
          if (!desc) return;
          show.desc = desc;
          const info = infos[i];
          if (!info) return;
          const btn = info.querySelector("a");
          const descEl = info.querySelector(".fnos-desc");
          if (descEl) {
            descEl.textContent = desc;
          } else if (btn) {
            const d = document.createElement("div");
            d.className = "fnos-desc";
            d.style.cssText = "flex:1 1 auto;min-height:0;-webkit-line-clamp:4;display:-webkit-box;-webkit-box-orient:vertical;overflow:hidden;font-size:14px;line-height:1.72;color:var(--fnos-hero-desc);letter-spacing:.35px;font-weight:500;text-indent:2em;mask-image:linear-gradient(180deg,rgba(0,0,0,1) 75%,rgba(0,0,0,0) 100%);-webkit-mask-image:linear-gradient(180deg,rgba(0,0,0,1) 75%,rgba(0,0,0,0) 100%)";
            d.textContent = desc;
            info.insertBefore(d, btn);
          }
        } catch (e) {
          log("desc error:", show.title, e);
        }
      }, i * 800);
    });
  }

  // src/preload/plugins/embyWall/carousel/api.ts
  var onShowsReady = null;
  function setOnShowsReady(fn) {
    onShowsReady = fn;
  }
  var SHOWS_CACHE_KEY = "fntv-carousel-shows-v1";
  var persistShows = () => {
    try {
      if (!S.apiShows.length) return;
      const snap = S.apiShows.map((s) => ({
        id: s.id,
        title: s.title,
        desc: s.desc,
        backdrop: s.backdrop,
        _backdropBlob: s._backdropBlob,
        poster: s.poster,
        logo: s.logo,
        genres: s.genres,
        rating: s.rating,
        year: s.year,
        totalEps: s.totalEps,
        localEps: s.localEps,
        totalSeasons: s.totalSeasons,
        localSeasons: s.localSeasons,
        statusText: s.statusText,
        mediaType: s.mediaType,
        strmTag: s.strmTag,
        _backdropIsPortrait: s._backdropIsPortrait
      }));
      sessionStorage.setItem(SHOWS_CACHE_KEY, JSON.stringify(snap));
    } catch (_) {
    }
  };
  var restoreShows = () => {
    if (S.apiShows.length > 0) return;
    try {
      const raw = sessionStorage.getItem(SHOWS_CACHE_KEY);
      if (!raw) return;
      const arr = JSON.parse(raw);
      if (Array.isArray(arr) && arr.length) {
        S.apiShows.length = 0;
        Array.prototype.push.apply(S.apiShows, arr);
        S.carouselLoadedButNone = arr.length === 0;
        log("[lc-950] \u4ECE sessionStorage \u6062\u590D\u8F6E\u64AD\u7F13\u5B58", arr.length, "\u9879(\u542B\u6A2A\u7248\u6D77\u62A5 data URL + \u7B80\u4ECB)");
      }
    } catch (_) {
    }
  };
  restoreShows();
  function extractTmdbId(data) {
    if (!data) return void 0;
    const direct = [
      data.tmdbId,
      data.tmdb_id,
      data.ProviderIds && (data.ProviderIds.Tmdb || data.ProviderIds.tmdb),
      data.externalIds && (data.externalIds.tmdb_id || data.externalIds.tmdb)
    ];
    for (const c of direct) {
      if (c != null && /^\d+$/.test(String(c).trim())) return String(c).trim();
    }
    const trimId = data.trimId || data.trim_id;
    if (typeof trimId === "string") {
      const m = trimId.match(/^(?:tt|tm)(\d+)$/i);
      if (m) return m[1];
    }
    return void 0;
  }
  function scrapeVisibleCards(root) {
    const cleanTitleOf = (raw) => raw.replace(/^[0-9.]+\s*/, "").replace(/共\s*\d+\s*季[^\n]*/g, "").replace(/\s*[·—]\s*\d{4}[-–]\d{4}\s*$/, "").trim();
    const map = /* @__PURE__ */ new Map();
    const scope = root || document;
    const links = scope.querySelectorAll('a[href*="/v/tv/"], a[href*="/v/movie/"]');
    for (let i = 0; i < links.length && map.size < 10; i++) {
      const a = links[i];
      const href = a.getAttribute("href") || "";
      const m = href.match(/\/v\/(tv|movie)\/([a-f0-9]{32})/);
      if (!m || map.has(m[2])) continue;
      let poster = "";
      const img = a.querySelector("img");
      if (img) {
        const s = img.currentSrc || img.src || img.getAttribute("src") || "";
        if (s && (s.includes("/v/api/v1/sys/img/") || /^https?:/i.test(s))) poster = s.startsWith("/") ? location.origin + s : s;
      }
      if (!poster) continue;
      let title = "";
      let el = a;
      for (let d = 0; d < 6 && !title; d++) {
        const t2 = (el.textContent || "").trim().replace(/\s+/g, " ");
        if (t2.length > 4) title = t2;
        el = el.parentElement;
      }
      if (!title) title = (a.getAttribute("title") || "").trim();
      if (!title) continue;
      map.set(m[2], {
        id: m[2],
        title: cleanTitleOf(title),
        poster,
        backdrop: poster,
        desc: "",
        mediaType: m[1],
        tmdbId: 0,
        totalEps: 0,
        localEps: 0,
        totalSeasons: 0,
        localSeasons: 0,
        year: 0,
        rating: 0,
        statusText: "",
        genres: []
      });
    }
    return Array.from(map.values());
  }
  async function waitLibIndex(maxWaitMs = 2e4) {
    const start = Date.now();
    while (Date.now() - start < maxWaitMs) {
      const idx = await ensureLibraryIndex();
      if (idx && idx.length > 0) return idx;
      await new Promise((r) => setTimeout(r, 1e3));
    }
    return ensureLibraryIndex();
  }
  async function scrapeAllPageFirstScreen(timeoutMs = 18e3, onProgress) {
    const cleanTitleOf = (raw) => {
      let t2 = (raw || "").replace(/\s+/g, " ").trim();
      t2 = t2.replace(/共\s*\d+\s*季[^\n,]*/g, "");
      t2 = t2.replace(/第?\s*\d+\s*季/g, "");
      t2 = t2.replace(/[·—\-~]\s*\d{4}[-–]\d{4}/g, "");
      t2 = t2.replace(/\b(19|20)\d{2}\b/g, "");
      t2 = t2.replace(/\b\d+(\.\d+)?\s*分?\b/g, "");
      t2 = t2.replace(/^\d+(\.\d+)?\s*/, "");
      return t2.replace(/\s+/g, " ").trim();
    };
    try {
      log("[lc-564] waiting for library index (retry loop, max", timeoutMs, "ms)...");
      const libIndex = await waitLibIndex(timeoutMs);
      log("[lc-564] library index ready:", libIndex.length, "items");
      const liveCards = scrapeVisibleCards();
      const posterById = /* @__PURE__ */ new Map();
      for (const c of liveCards) {
        if (c && c.id && c.poster) posterById.set(c.id, c.poster);
      }
      log("[lc-565] live-page posters by id:", posterById.size, "available (for poster merge)");
      const cards = [];
      const seen = /* @__PURE__ */ new Set();
      for (let i = 0; i < libIndex.length && cards.length < CAROUSEL_SCRAPE_CAP; i++) {
        const item = libIndex[i];
        const idMatch = (item.href || "").match(/([a-f0-9]{32})/);
        const id = idMatch ? idMatch[1] : "";
        if (!id || seen.has(id)) continue;
        const title = cleanTitleOf(item.title || "");
        if (!title) continue;
        const poster = posterById.get(id) || item.poster || "";
        seen.add(id);
        cards.push({
          id,
          title,
          poster,
          backdrop: poster,
          desc: "",
          mediaType: item.mediaType || "tv",
          tmdbId: 0,
          totalEps: 0,
          localEps: 0,
          totalSeasons: 0,
          localSeasons: 0,
          year: 0,
          rating: 0,
          statusText: "",
          genres: []
        });
        await new Promise((r) => setTimeout(r, 80));
        try {
          if (onProgress) onProgress(cards.length);
        } catch (e) {
        }
      }
      log("[lc-565] all-page first-screen scrape done:", cards.length, "cards; order:", cards.map((c) => c.title.substring(0, 8)).join(" \u2192 "));
      return cards;
    } catch (e) {
      log("[lc-564] ensureLibraryIndex error:", e);
      return [];
    }
  }
  async function fetchShowsViaIPC(base) {
    if (location.protocol === "file:") return S.apiShows;
    if (S.apiLoaded) return S.apiShows;
    if (S.apiLoading) return S.apiShows;
    const p = location.pathname;
    if (p !== "/v" && p !== "/v/" && p !== "/") {
      watchHomeThenFetch(base);
      return S.apiShows;
    }
    S.apiLoading = true;
    const finishEmpty = (msg, reason) => {
      const setText = () => {
        const txt = S.carouselContainer ? S.carouselContainer.querySelector(".fnos-ph-text") : null;
        if (txt) txt.textContent = msg;
      };
      setText();
      completeCarouselProgress(() => {
        if (S.carouselStatusEl) S.carouselStatusEl.textContent = "\u672A\u52A0\u8F7D\u5230\u5185\u5BB9";
        setText();
      }, reason);
    };
    try {
      clog("[lc-1083] fetching recognized shows via item/list API (primary source)...");
      let newShows = await fetchRecognizedShows(base, CAROUSEL_SCRAPE_CAP);
      S.diagLastShows = newShows;
      if (newShows.length > 0) updateCarouselProgress(newShows.length);
      if (newShows.length === 0) {
        clog("[lc-1083] item/list \u8FD4\u56DE 0, \u515C\u5E951: scraping /v/list/all first screen...");
        newShows = await scrapeAllPageFirstScreen(18e3, (n) => updateCarouselProgress(n));
        S.diagLastShows = newShows;
        log("[lc-561] all-page scrape returned", newShows.length, "cards");
      }
      if (newShows.length === 0) {
        log("[lc-561] all-page scrape 0 cards, fallback: scrape current page live DOM");
        newShows = scrapeVisibleCards().slice(0, 10);
        log("[lc-561] live-DOM fallback got", newShows.length, "cards");
        if (newShows.length > 0) updateCarouselProgress(newShows.length);
      }
      clog("[lc-561] selected", newShows.length, "carousel items, order:", newShows.map((s) => {
        var _a;
        return (_a = s.title) == null ? void 0 : _a.substring(0, 8);
      }).join(" \u2192 "));
      if (newShows.length > 0) {
        S.apiShows.length = 0;
        Array.prototype.push.apply(S.apiShows, newShows);
        S.apiLoaded = true;
        S.carouselInited = false;
        S.carouselLoadedButNone = false;
        log("[lc-569] fetching item details for", newShows.length, "items (live-DOM landscape + API)...");
        const domLand = scrapeLandscapeBackdrops();
        log("[lc-569] live landscape backdrops by id:", domLand.size, "available");
        const detailsPromise = Promise.all(newShows.map(async (s) => {
          const fromDom = domLand.get(s.id);
          if (fromDom) s.backdrop = fromDom;
          const detail = await fetchItemDetail(base, s.id);
          if (!detail) return !!fromDom;
          if (detail.backdrop && !fromDom) s.backdrop = detail.backdrop;
          if (detail.poster && !s.poster) s.poster = detail.poster;
          if (detail.logo) s.logo = detail.logo;
          if (detail.strmTag) s.strmTag = detail.strmTag;
          if (detail.totalEps) s.totalEps = detail.totalEps;
          if (detail.localEps) s.localEps = detail.localEps;
          if (detail.totalSeasons) s.totalSeasons = detail.totalSeasons;
          if (detail.localSeasons) s.localSeasons = detail.localSeasons;
          if (detail.year) s.year = detail.year;
          if (detail.rating) s.rating = detail.rating;
          if (detail.statusText) s.statusText = detail.statusText;
          if (detail.genres && detail.genres.length) s.genres = detail.genres;
          if (detail.desc) s.desc = detail.desc;
          if (detail.title) s.title = detail.title;
          return true;
        }));
        const isLandscapeBackdrop = (s) => {
          const b = s && s.backdrop || "";
          return !!b && !/poster-|poster\/|\/poster/i.test(b);
        };
        let revealAttempts = 0;
        const revealOnce = () => {
          if (S.carouselRevealed) {
            log("[lc-622] carousel already revealed, skip re-render");
            return;
          }
          const landscapeCount = newShows.filter(isLandscapeBackdrop).length;
          if (landscapeCount === 0 && revealAttempts < 3) {
            revealAttempts++;
            clog("[lc-624] \u65E0\u6A2A\u7248 backdrop \u5C31\u7EEA(", landscapeCount, "/", newShows.length, "), \u5EF6\u8FDF reveal (attempt", revealAttempts, ")");
            window.setTimeout(revealOnce, 1500);
            return;
          }
          if (landscapeCount === 0) {
            clog("[lc-624] \u59CB\u7EC8\u65E0\u6A2A\u7248 backdrop, \u5F3A\u5236 reveal(\u5C06\u663E\u793A\u5360\u4F4D\u80CC\u666F\u800C\u975E\u7AD6\u7248\u6D77\u62A5)");
            const miss = newShows.filter((s) => !isLandscapeBackdrop(s)).map((s) => `${(s.title || "").substring(0, 12)}${s.strmTag ? "(STRM:" + s.strmTag + ")" : ""}`);
            clog("[DIAG] \u65E0\u6A2A\u7248backdrop\u7684\u9879:", miss.length ? miss.join(", ") : "(\u65E0)");
          }
          S.carouselRevealed = true;
          S.carouselInited = false;
          if (onShowsReady) onShowsReady();
        };
        const revealTimer = setTimeout(() => {
          clog("[lc-624] detail fetch timeout(8s), revealing carousel with fallback");
          completeCarouselProgress(revealOnce, "revealTimer-8s-timeout");
        }, 8e3);
        detailsPromise.then(async () => {
          clearTimeout(revealTimer);
          const withData = newShows.filter((s) => s.totalEps || s.localEps || s.backdrop || s.poster || s.logo).length;
          clog("[lc-569] item details enriched:", withData, "/", newShows.length);
          const pool = newShows.slice();
          const settled = await Promise.all(pool.map(async (s) => ({ s, blob: await resolveShowBackdrop(s, base) })));
          const picked = [];
          for (const x of settled) {
            if (picked.length >= CAROUSEL_TARGET) break;
            if (x.blob) {
              x.s._backdropBlob = x.blob;
              picked.push(x.s);
            } else log("[lc-768] \u8DF3\u8FC7\u65E0\u6CD5\u52A0\u8F7D\u6D77\u62A5\u7684\u9879(\u7591\u4F3C STR/\u7F51\u76D8):", (x.s.title || "").substring(0, 16), x.s.strmTag || "");
          }
          if (picked.length === 0) {
            clog("[lc-768] \u5168\u90E8\u5019\u9009\u9879\u6D77\u62A5\u5747\u65E0\u6CD5\u52A0\u8F7D(\u7591\u4F3C\u5747\u4E3A STR/\u7F51\u76D8)\uFF0C\u4E3B\u9875\u663E\u793A\u300C\u6682\u672A\u652F\u6301STRM\u6D77\u62A5\u300D");
          } else {
            clog("[lc-768] \u8F6E\u64AD\u5019\u9009\u53D6\u9F50", picked.length, "/", CAROUSEL_TARGET, "\u4E2A\u53EF\u52A0\u8F7D\u6D77\u62A5");
          }
          S.carouselLoadedButNone = picked.length === 0;
          S.apiShows.length = 0;
          Array.prototype.push.apply(S.apiShows, picked);
          persistShows();
          completeCarouselProgress(revealOnce, "details-ready");
        }).catch((e) => {
          clearTimeout(revealTimer);
          log("[lc-569] item detail fetch error:", e);
          completeCarouselProgress(revealOnce, "details-error");
        });
      } else {
        clog("[lc-561] all sources returned 0 \u2014 leaving native media library visible");
        finishEmpty("\u5A92\u4F53\u5E93\u6682\u65E0\u5DF2\u8BC6\u522B\u7684\u5F71\u89C6\uFF0C\u6216\u52A0\u8F7D\u5931\u8D25\uFF0C\u8BF7\u5237\u65B0\u91CD\u8BD5", "no-shows");
      }
    } catch (e) {
      clog("[lc-561] fetch error:", e);
      finishEmpty("\u52A0\u8F7D\u5931\u8D25\uFF0C\u8BF7\u5237\u65B0\u91CD\u8BD5", "fetch-error");
    }
    S.apiLoading = false;
    return S.apiShows;
  }
  var _carouselWatchArmed = false;
  function watchHomeThenFetch(base) {
    if (_carouselWatchArmed) return;
    _carouselWatchArmed = true;
    const trigger = () => {
      const hp = location.pathname;
      if ((hp === "/v" || hp === "/v/" || hp === "/") && !S.apiLoaded && !S.apiLoading) {
        fetchShowsViaIPC(base);
      }
    };
    window.addEventListener("popstate", trigger);
    const iv = setInterval(() => {
      const hp = location.pathname;
      if (hp === "/v" || hp === "/v/" || hp === "/") {
        clearInterval(iv);
        trigger();
      }
    }, 1500);
  }

  // src/preload/plugins/embyWall/carousel/logo.ts
  async function resolveShowLogo(show, base) {
    try {
      if (show.logo) {
        const full = show.logo.startsWith("http") ? show.logo : `${base}/v/api/v1/${show.logo}`;
        const b = await fetchImageAuth(full);
        if (b) return b;
      }
      if (show.tmdbId || show.title) {
        const { ipcRenderer: ipcRenderer2 } = (init_electron(), __toCommonJS(electron_exports));
        const logoArg = { mediaType: show.mediaType || "tv" };
        if (show.tmdbId) logoArg.id = show.tmdbId;
        else logoArg.title = show.title;
        const r = await ipcRenderer2.invoke("tmdb:logo", logoArg);
        if (!r || !r.ok) return null;
        const paths = r.logoPaths && r.logoPaths.length ? r.logoPaths : r.logoPath ? [r.logoPath] : [];
        let whiteFallback = null;
        for (const p of paths) {
          try {
            const url = "https://image.tmdb.org/t/p/w500" + p;
            const img = await ipcRenderer2.invoke("tmdb:image", url);
            if (!img || !img.ok || !img.dataUrl) continue;
            if (await isPureWhitePng(img.dataUrl)) {
              if (!whiteFallback) whiteFallback = img.dataUrl;
              continue;
            }
            return img.dataUrl;
          } catch (e) {
          }
        }
        if (whiteFallback) return whiteFallback;
      }
      return null;
    } catch (e) {
      log("resolveShowLogo err:", show && show.title || "", e);
      return null;
    }
  }
  function applyTitleLogo(base, shows, infos) {
    if (!S.carouselLogoEnabled) return;
    shows.forEach((show, i) => {
      const info = infos[i];
      if (!info) return;
      if (show.logo) {
        setTimeout(async () => {
          try {
            const full = show.logo.startsWith("http") ? show.logo : `${base}/v/api/v1/${show.logo}`;
            const b = await fetchImageAuth(full);
            if (b) {
              swapTitleToLogo(info, b);
              log("fnOS logo applied:", show.title);
            } else log("fnOS logo fetch fail:", show.title);
          } catch (e) {
            log("local logo err:", show.title, e);
          }
        }, i * 600);
      } else if (show.tmdbId || show.title) {
        setTimeout(async () => {
          try {
            const { ipcRenderer: ipcRenderer2 } = (init_electron(), __toCommonJS(electron_exports));
            const logoArg = { mediaType: show.mediaType || "tv" };
            if (show.tmdbId) logoArg.id = show.tmdbId;
            else logoArg.title = show.title;
            const r = await ipcRenderer2.invoke("tmdb:logo", logoArg);
            if (!r || !r.ok) {
              log("tmdb logo none:", show.title, r && r.error || "\u65E0 logo");
              return;
            }
            const paths = r.logoPaths && r.logoPaths.length ? r.logoPaths : r.logoPath ? [r.logoPath] : [];
            let whiteFallback = null;
            for (const p of paths) {
              try {
                const url = "https://image.tmdb.org/t/p/w500" + p;
                const img = await ipcRenderer2.invoke("tmdb:image", url);
                if (!img || !img.ok || !img.dataUrl) continue;
                if (await isPureWhitePng(img.dataUrl)) {
                  if (!whiteFallback) whiteFallback = img.dataUrl;
                  log("tmdb logo \u7EAF\u767D\u5019\u9009(\u7559\u4F5C\u515C\u5E95):", show.title, p);
                  continue;
                }
                show.tmdbLogo = img.dataUrl;
                swapTitleToLogo(info, img.dataUrl);
                log("tmdb logo applied:", show.title);
                return;
              } catch (e) {
                log("tmdb logo candidate err:", show.title, e);
              }
            }
            if (whiteFallback) {
              show.tmdbLogo = whiteFallback;
              swapTitleToLogo(info, whiteFallback);
              log("tmdb logo applied(\u7EAF\u767D\u515C\u5E95):", show.title);
              return;
            }
            log("tmdb logo \u5168\u90E8\u5019\u9009\u4E0D\u53EF\u7528:", show.title);
          } catch (e) {
            log("tmdb logo err:", show.title, e);
          }
        }, i * 600);
      } else if (show.logo) {
        setTimeout(async () => {
          try {
            const full = show.logo.startsWith("http") ? show.logo : `${base}/v/api/v1/${show.logo}`;
            const b = await fetchImageAuth(full);
            if (b) swapTitleToLogo(info, b);
          } catch (e) {
            log("local logo err:", show.title, e);
          }
        }, i * 600);
      }
    });
  }
  var _backfilledGuids = /* @__PURE__ */ new Set();
  function fnNonce() {
    return String(Math.floor(Math.random() * 9e5) + 1e5);
  }
  function dataUrlToBlob(dataUrl) {
    var _a;
    const comma = dataUrl.indexOf(",");
    const meta = dataUrl.slice(0, comma);
    const b64 = dataUrl.slice(comma + 1);
    const mime = ((_a = /:(.*?);/.exec(meta)) == null ? void 0 : _a[1]) || "image/png";
    const bin = atob(b64);
    const arr = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) arr[i] = bin.charCodeAt(i);
    return new Blob([arr], { type: mime });
  }
  async function fnosGetEditDetail(origin, guid) {
    try {
      const { ipcRenderer: ipcRenderer2 } = (init_electron(), __toCommonJS(electron_exports));
      const body = { item_guid: guid, nonce: fnNonce() };
      const authx = await ipcRenderer2.invoke("fnos-gen-authx", "/v/api/v1/item/getEditDetail", body).catch(() => "");
      const resp = await fetch(`${origin}/v/api/v1/item/getEditDetail`, {
        method: "POST",
        credentials: "include",
        headers: { "Content-Type": "application/json", ...authx ? { Authx: authx } : {} },
        body: JSON.stringify(body)
      });
      if (!resp.ok) {
        log("[\u56DE\u586B] getEditDetail HTTP", resp.status, guid);
        return null;
      }
      const j = await resp.json().catch(() => null);
      if (!j || j.code !== 0) {
        log("[\u56DE\u586B] getEditDetail \u4E1A\u52A1\u5931\u8D25", JSON.stringify(j).substring(0, 200));
        return null;
      }
      return j.data || null;
    } catch (e) {
      log("[\u56DE\u586B] getEditDetail \u5F02\u5E38", String(e).substring(0, 120));
      return null;
    }
  }
  async function uploadLogoToFnos(origin, dataUrl) {
    var _a;
    try {
      const { ipcRenderer: ipcRenderer2 } = (init_electron(), __toCommonJS(electron_exports));
      const blob = dataUrlToBlob(dataUrl);
      const fd = new FormData();
      fd.append("file", blob, "logo.png");
      fd.append("image_type", "logo");
      const signData = { image_type: "logo", nonce: fnNonce() };
      const authx = await ipcRenderer2.invoke("fnos-gen-authx", "/v/api/v1/image/temp/upload", signData).catch(() => "");
      const resp = await fetch(`${origin}/v/api/v1/image/temp/upload`, {
        method: "POST",
        credentials: "include",
        headers: { ...authx ? { Authx: authx } : {} },
        body: fd
      });
      if (!resp.ok) {
        log("[\u56DE\u586B] upload HTTP", resp.status);
        return null;
      }
      const j = await resp.json().catch(() => null);
      if (!j || j.code !== 0 || !((_a = j.data) == null ? void 0 : _a.hash_path)) {
        log("[\u56DE\u586B] upload \u4E1A\u52A1\u5931\u8D25", JSON.stringify(j).substring(0, 200));
        return null;
      }
      return j.data.hash_path;
    } catch (e) {
      log("[\u56DE\u586B] upload \u5F02\u5E38", String(e).substring(0, 120));
      return null;
    }
  }
  async function saveEditDetail(origin, data, logoHashPath) {
    try {
      const { ipcRenderer: ipcRenderer2 } = (init_electron(), __toCommonJS(electron_exports));
      const body = { ...data, logos: logoHashPath, logos_locked: true, nonce: fnNonce() };
      const authx = await ipcRenderer2.invoke("fnos-gen-authx", "/v/api/v1/item/saveEditDetail", body).catch(() => "");
      const resp = await fetch(`${origin}/v/api/v1/item/saveEditDetail`, {
        method: "POST",
        credentials: "include",
        headers: { "Content-Type": "application/json", ...authx ? { Authx: authx } : {} },
        body: JSON.stringify(body)
      });
      if (!resp.ok) {
        log("[\u56DE\u586B] saveEditDetail HTTP", resp.status);
        return false;
      }
      const j = await resp.json().catch(() => null);
      if (!j || j.code !== 0) {
        log("[\u56DE\u586B] saveEditDetail \u4E1A\u52A1\u5931\u8D25", JSON.stringify(j).substring(0, 200));
        return false;
      }
      return true;
    } catch (e) {
      log("[\u56DE\u586B] saveEditDetail \u5F02\u5E38", String(e).substring(0, 120));
      return false;
    }
  }
  function backfillDetailLogo() {
    if (!S.carouselLogoEnabled) return;
    if (!isDetailPage()) return;
    const m = location.href.match(/\/v\/(tv|movie)\/([a-f0-9]{32})/);
    if (!m) return;
    const guid = m[2];
    const mediaType = m[1] === "tv" ? "tv" : "movie";
    if (_backfilledGuids.has(guid)) return;
    _backfilledGuids.add(guid);
    const origin = location.origin;
    setTimeout(async () => {
      try {
        const { ipcRenderer: ipcRenderer2 } = (init_electron(), __toCommonJS(electron_exports));
        const data = await fnosGetEditDetail(origin, guid);
        if (!data) return;
        if (data.logos && String(data.logos).trim()) {
          log("[\u56DE\u586B] \u5DF2\u6709 logo, \u8DF3\u8FC7", guid, String(data.logos).substring(0, 80));
          return;
        }
        const tmdbId = extractTmdbId(data);
        const title = (data.title || "").trim();
        if (!tmdbId && !title) {
          log("[\u56DE\u586B] \u65E0 tmdbId \u4E14\u65E0\u6807\u9898, \u8DF3\u8FC7", guid);
          return;
        }
        const logoArg = { mediaType };
        if (tmdbId) logoArg.id = tmdbId;
        else logoArg.title = title;
        const r = await ipcRenderer2.invoke("tmdb:logo", logoArg);
        if (!r || !r.ok) {
          log("[\u56DE\u586B] TMDB \u65E0 logo", tmdbId || title);
          return;
        }
        const paths = r.logoPaths && r.logoPaths.length ? r.logoPaths : r.logoPath ? [r.logoPath] : [];
        for (const p of paths) {
          try {
            const url = "https://image.tmdb.org/t/p/w500" + p;
            const img = await ipcRenderer2.invoke("tmdb:image", url);
            if (!img || !img.ok || !img.dataUrl) continue;
            if (await isPureWhitePng(img.dataUrl)) {
              log("[\u56DE\u586B] \u7EAF\u767D\u8DF3\u8FC7", p);
              continue;
            }
            const hashPath = await uploadLogoToFnos(origin, img.dataUrl);
            if (!hashPath) {
              log("[\u56DE\u586B] \u4E0A\u4F20\u5931\u8D25", p);
              continue;
            }
            const saved = await saveEditDetail(origin, data, hashPath);
            if (saved) {
              log("[\u56DE\u586B] \u2705 \u5DF2\u5199\u56DE logo \u2192 guid=" + guid + " path=" + hashPath);
              return;
            }
            log("[\u56DE\u586B] \u4FDD\u5B58\u5931\u8D25", p);
          } catch (e) {
            log("[\u56DE\u586B] \u5019\u9009\u5931\u8D25", p, String(e).substring(0, 80));
          }
        }
        log("[\u56DE\u586B] \u65E0\u53EF\u7528 logo", guid);
      } catch (e) {
        log("[\u56DE\u586B] err", String(e).substring(0, 120));
      }
    }, 800);
  }
  function swapTitleToLogo(info, src) {
    const slide = info.closest(".fnos-slide");
    const logoEl = slide == null ? void 0 : slide.querySelector(".fnos-logo");
    if (!logoEl) return;
    logoEl.src = src;
    logoEl.style.display = "block";
  }
  function isPureWhitePng(dataUrl) {
    return new Promise((resolve) => {
      const img = new Image();
      img.onload = () => {
        try {
          const w = img.naturalWidth, h = img.naturalHeight;
          if (!w || !h) {
            resolve(true);
            return;
          }
          const c = document.createElement("canvas");
          c.width = w;
          c.height = h;
          const ctx = c.getContext("2d");
          if (!ctx) {
            resolve(false);
            return;
          }
          ctx.drawImage(img, 0, 0);
          const px = ctx.getImageData(0, 0, w, h).data;
          let visible = 0, white = 0;
          for (let i = 0; i < px.length; i += 4) {
            const a = px[i + 3];
            if (a < 16) continue;
            visible++;
            if (px[i] >= 245 && px[i + 1] >= 245 && px[i + 2] >= 245) white++;
          }
          if (visible < 25) {
            resolve(true);
            return;
          }
          resolve(white / visible >= 0.9);
        } catch (e) {
          resolve(false);
        }
      };
      img.onerror = () => resolve(false);
      img.src = dataUrl;
    });
  }
  function applyCarouselLogoNow() {
    if (!S.carouselInfos.length) return;
    if (S.carouselLogoEnabled) {
      applyTitleLogo(S.carouselBase, S.carouselShows, S.carouselInfos);
    } else {
      S.carouselInfos.forEach((info) => {
        const slide = info.closest(".fnos-slide");
        const l = slide == null ? void 0 : slide.querySelector(".fnos-logo");
        if (l) {
          l.style.display = "none";
          l.src = "";
        }
      });
    }
  }

  // src/preload/plugins/embyWall/login.ts
  init_electron();
  (function autoJumpToTv() {
    const tryJump = () => {
      try {
        if (sessionStorage.getItem("fntv-system-intent") === "1") return;
        if (isFntvTvPage()) return;
        const p = location.pathname || "/";
        if (p !== "/") return;
        const target = location.origin + "/v";
        if (location.href === target) return;
        ipcRenderer.send(
          "renderer-desktop-fix",
          "\u767B\u5F55\u540E\u81EA\u52A8\u8DF3\u5F71\u89C6: \u5F53\u524D\u5728\u98DE\u725B\u539F\u751F\u684C\u9762(/), \u8DF3\u8F6C\u5230 /v"
        );
        location.href = target;
      } catch (e) {
      }
    };
    if (document.readyState === "loading") {
      document.addEventListener("DOMContentLoaded", () => setTimeout(tryJump, 1500));
    } else {
      setTimeout(tryJump, 1500);
    }
  })();
  (function autoFillVLogin() {
    if (location.pathname !== "/v/login") return;
    const { ipcRenderer: ipcRenderer2 } = (init_electron(), __toCommonJS(electron_exports));
    function triggerInput(input, value) {
      const desc = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, "value");
      if (!desc || !desc.set) {
        input.value = value;
        return;
      }
      desc.set.call(input, value);
      input.dispatchEvent(new Event("input", { bubbles: true }));
      input.dispatchEvent(new Event("change", { bubbles: true }));
    }
    setTimeout(() => {
      try {
        ipcRenderer2.send("get-config");
        ipcRenderer2.once("config-data", (_e, data) => {
          try {
            const config = data && data.config || {};
            const history2 = data && data.history || [];
            let username = config.account || "";
            let password = "";
            const domain = config.domain || "";
            for (const h of history2) {
              if (h.domain === domain && h.account === username && h.password) {
                password = h.password;
                break;
              }
            }
            if (!username) {
              log("[lc-213] /v/login \u81EA\u52A8\u586B\u5145\u8DF3\u8FC7: \u65E0\u4FDD\u5B58\u7684\u8D26\u53F7");
              return;
            }
            const uInput = document.getElementById("username") || document.querySelector('input[name="username"]') || document.querySelector('input[placeholder*="\u7528\u6237\u540D"]') || document.querySelector('input[placeholder*="\u8D26\u53F7"]') || function() {
              const inputs = document.querySelectorAll('input[type="text"], input:not([type])');
              return inputs.length > 0 ? inputs[0] : null;
            }();
            const pInput = document.getElementById("password") || document.querySelector('input[name="password"]') || document.querySelector('input[placeholder*="\u5BC6\u7801"]') || function() {
              const inputs = document.querySelectorAll('input[type="password"]');
              return inputs.length > 0 ? inputs[0] : null;
            }();
            if (!uInput) {
              log("[lc-213] /v/login \u672A\u627E\u5230\u7528\u6237\u540D\u8F93\u5165\u6846");
              return;
            }
            log(`[lc-213] /v/login \u81EA\u52A8\u586B\u5145: \u7528\u6237\u540D=${username}, \u5BC6\u7801=${password ? "\u6709" : "\u65E0(\u672A\u8BB0\u4F4F\u5BC6\u7801)"}`);
            triggerInput(uInput, username);
            if (password && pInput) {
              triggerInput(pInput, password);
              setTimeout(() => {
                const btn = document.querySelector('button[type="submit"]') || Array.from(document.querySelectorAll("button")).find((b) => /登录/.test(b.innerText)) || document.querySelector('input[type="submit"]');
                if (btn) {
                  btn.click();
                  log("[lc-213] /v/login \u5DF2\u81EA\u52A8\u70B9\u51FB\u767B\u5F55");
                } else {
                  log("[lc-213] /v/login \u672A\u627E\u5230\u767B\u5F55\u6309\u94AE");
                }
              }, 400);
            } else {
              log('[lc-213] /v/login \u4EC5\u586B\u5145\u4E86\u7528\u6237\u540D, \u5BC6\u7801\u4E3A\u7A7A(\u9700\u7528\u6237\u624B\u52A8\u8F93\u5165\u6216\u52FE\u9009"\u8BB0\u4F4F\u5BC6\u7801")');
            }
          } catch (e) {
            log("[lc-213] /v/login \u81EA\u52A8\u586B\u5145\u5904\u7406\u5F02\u5E38:", String(e).slice(0, 120));
          }
        });
      } catch (e) {
        log("[lc-213] /v/login \u81EA\u52A8\u586B\u5145\u5F02\u5E38:", String(e).slice(0, 120));
      }
    }, 800);
  })();
  function toFileUrl(p) {
    if (!p) return "";
    if (/^file:\/\//i.test(p)) return p;
    const norm = p.replace(/\\/g, "/");
    if (/^[a-zA-Z]:\//.test(norm)) return "file:///" + norm;
    if (norm.startsWith("/")) return "file://" + norm;
    return "file:///" + norm;
  }
  function applyLoginBgVar(p) {
    if (p) {
      document.documentElement.style.setProperty("--fnos-login-bg", 'url("' + toFileUrl(p) + '")');
    } else {
      document.documentElement.style.setProperty("--fnos-login-bg", "");
    }
  }

  // src/preload/plugins/embyWall/carousel/render.ts
  function destroyCarousel() {
    if (S.carouselCleanup) {
      try {
        S.carouselCleanup();
      } catch {
      }
      S.carouselCleanup = null;
    }
    if (S.carouselContainer && !document.body.contains(S.carouselContainer)) {
      S.carouselInited = false;
      S.carouselContainer = null;
      S.carouselWrapper = null;
      S.carouselPosterStrip = null;
    }
  }
  function resumeCarousel() {
    if (!(S.carouselContainer && document.body.contains(S.carouselContainer))) return;
    if (S.carouselResume) {
      try {
        S.carouselResume();
      } catch (e) {
        log("[lc-946] resumeCarousel error: " + String(e).substring(0, 80));
      }
    }
  }
  function findMediaLibrarySection() {
    if (isModalOpen()) return null;
    const labelRe = /媒体库|片库|影视库|library|my\s*media/i;
    const known = document.querySelectorAll(".relative.flex.flex-col.gap-6 > div");
    for (const s of Array.from(known)) {
      const strong = s.querySelector("strong");
      if (strong && labelRe.test(strong.textContent || "")) return s;
    }
    const flexCols = document.querySelectorAll('div[class*="flex-col"]');
    for (const s of Array.from(flexCols)) {
      const head = s.querySelector("strong,h2,h3");
      if (head && labelRe.test(head.textContent || "")) return s;
    }
    const heads = document.querySelectorAll("strong,h2,h3");
    for (const h of Array.from(heads)) {
      if (!labelRe.test(h.textContent || "")) continue;
      let el = h.parentElement;
      while (el && el !== document.body && el.parentElement) {
        const cls = el.className || "";
        if (el.children.length >= 1 && /flex|grid|relative|section/i.test(cls)) return el;
        el = el.parentElement;
      }
    }
    return null;
  }
  function isModalOpen() {
    return !!document.querySelector(
      '[role="dialog"], .semi-modal-mask, .semi-modal-wrapper, .semi-modal, [aria-modal="true"]'
    );
  }
  function injectCarousel() {
    log("injectCarousel called, S.carouselInited=", S.carouselInited, "S.apiShows.length=", S.apiShows.length);
    if (S.carouselInited) return;
    destroyCarousel();
    const p = location.pathname;
    if (p !== "/v" && p !== "/v/") {
      return;
    }
    if (isModalOpen()) {
      return;
    }
    let target = null;
    let rebuild = false;
    if (S.carouselWrapper && document.body.contains(S.carouselWrapper)) {
      target = S.carouselWrapper.parentElement;
      rebuild = true;
      log("rebuild: reusing section(parent of existing wrapper)");
    } else {
      target = findMediaLibrarySection();
      if (target) log("media-library section found via robust search");
    }
    if (!target) {
      log("no target");
      return;
    }
    log("target found on", location.href, rebuild ? "(rebuild)" : "(first)");
    if (!document.getElementById("fnos-hero-action-style")) {
      const actSt = document.createElement("style");
      actSt.id = "fnos-hero-action-style";
      actSt.textContent = `
/* \u6BCF\u884C\u53EA\u6709\u4E00\u4E2A\u4E3B CTA(\u5F00\u59CB\u89C2\u770B)\uFF1B\u6B21\u8981\u52A8\u4F5C(More)\u4EE5\u300C\u66F4\u4F4E\u7684\u586B\u5145\u5C42\u7EA7\u300D\u4ECE\u5C5E\uFF0C\u4E0D\u9760 opacity \u538B\u6697\u6587\u5B57 */
.fnos-action{display:flex;align-items:center;gap:12px;padding-top:6px;flex-shrink:0;margin-top:auto}
.fnos-play,.fnos-more{
  position:relative;overflow:hidden;isolation:isolate;   /* \u6D41\u5149\u88C1\u5207\u5728\u80F6\u56CA\u5185 + \u72EC\u7ACB\u5C42\u53E0 */
  display:inline-flex;align-items:center;justify-content:center;
  box-sizing:border-box;min-height:48px;            /* \u226544pt \u89E6\u63A7\u533A */
  border:none;                                        /* \u65E0\u63CF\u8FB9 */
  border-radius:999px;                               /* \u80F6\u56CA\u5F62 */
  text-decoration:none;white-space:nowrap;cursor:pointer;
  -webkit-user-select:none;user-select:none;
  -webkit-tap-highlight-color:transparent;touch-action:manipulation;  /* \u53BB\u70B9\u51FB\u95EA\u84DD / 300ms \u5EF6\u8FDF */
  transition:transform .22s cubic-bezier(.2,.8,.3,1),background-color .22s ease,opacity .18s ease;
}
/* \u6D41\u5149\uFF1A\u5E38\u9A7B\u4E8E\u80F6\u56CA\u5185\uFF0Chover \u65F6\u4ECE\u5DE6\u626B\u5230\u53F3\uFF08\u65E0\u63CF\u8FB9\u3001\u65E0\u9634\u5F71\uFF09 */
.fnos-play::before,.fnos-more::before{
  content:'';position:absolute;top:0;left:-75%;width:50%;height:100%;
  background:linear-gradient(115deg,
    rgba(255,255,255,0) 0%,
    rgba(255,255,255,.22) 50%,
    rgba(255,255,255,0) 100%);
  transform:skewX(-18deg);
  transition:left .75s cubic-bezier(.25,.8,.4,1);
  z-index:-1;pointer-events:none;
}
.fnos-play:hover::before,.fnos-more:hover::before{left:130%}
.fnos-play{
  gap:10px;padding:0 30px;
  background:var(--fnos-hero-play-bg);
  color:var(--fnos-hero-play-text);
  font-size:16px;font-weight:600;letter-spacing:.3px;   /* \u4E2D\u6587\u4E0D\u7528\u5927\u5B57\u8DDD */
  backdrop-filter:blur(14px) saturate(130%);-webkit-backdrop-filter:blur(14px) saturate(130%);
}
.fnos-play:hover{transform:translateY(-1px);background:var(--fnos-hero-play-hover)}
.fnos-more{
  gap:6px;padding:0 20px;
  background:rgba(255,255,255,.10);
  color:var(--fnos-hero-desc);
  font-size:15px;font-weight:600;letter-spacing:.3px;
  backdrop-filter:blur(14px) saturate(130%);-webkit-backdrop-filter:blur(14px) saturate(130%);
}
.fnos-more:hover{transform:translateY(-1px);background:rgba(255,255,255,.17)}
.fnos-play:active,.fnos-more:active{transform:scale(.97)}   /* \u6309\u538B\u53CD\u9988 */
.fnos-play:focus-visible,.fnos-more:focus-visible{outline:2px solid var(--fnos-ui-accent,#8f6fe8);outline-offset:3px}
.fnos-more.is-loading{opacity:.6;pointer-events:none}        /* \u89E3\u6790\u5B63\u8DEF\u7531\u65F6\u7684\u52A0\u8F7D\u6001 */
.fnos-play.is-loading{opacity:.6;pointer-events:none}         /* [lc-900] PLAY \u4E5F\u8D70\u4E8C\u7EA7\u8DEF\u7531, \u89E3\u6790\u65F6\u52A0\u8F7D\u6001 */
@media (prefers-reduced-motion: reduce){                     /* \u5C0A\u91CD\u7CFB\u7EDF\u300C\u51CF\u5F31\u52A8\u6001\u6548\u679C\u300D */
  .fnos-play,.fnos-more{transition:background-color .15s ease}
  .fnos-play:hover,.fnos-more:hover,.fnos-play:active,.fnos-more:active{transform:none}
  .fnos-play::before,.fnos-more::before,.fnos-play:hover::before,.fnos-more:hover::before{transition:none;left:-75%}
}
`;
      (document.head || document.documentElement).appendChild(actSt);
    }
    if (S.apiShows.length === 0) {
      if (S.carouselLoadedButNone) {
        if (!S.placeholderInited) {
          log("all candidates unloadable(STR/\u7F51\u76D8), showing \u6682\u672A\u652F\u6301STRM\u6D77\u62A5 tip");
          buildStrmUnsupportedTip(target);
          S.placeholderInited = true;
        }
        return;
      }
      if (!S.placeholderInited) {
        log("api not ready, building loading skeleton with progress count");
        buildLoadingPlaceholder(target);
        S.placeholderInited = true;
      }
      return;
    }
    S.placeholderInited = false;
    S.carouselProgressEl = null;
    S.carouselInited = true;
    S.carouselUpdatedAt = Date.now();
    log("carousel data ready at", new Date(S.carouselUpdatedAt).toLocaleString("zh-CN"));
    const shows = S.apiShows;
    log("injecting", shows.length, "shows (api:", S.apiShows.length, ")");
    const base = location.origin;
    let currentIdx = 0;
    const infos = [];
    let wrapper;
    if (rebuild && S.carouselWrapper) {
      wrapper = S.carouselWrapper;
      wrapper.innerHTML = "";
    } else {
      target.innerHTML = "";
      target.style.borderTop = "none";
      target.style.boxShadow = "none";
      target.style.marginTop = "0";
      target.style.background = "transparent";
      wrapper = document.createElement("div");
      wrapper.style.cssText = "padding:0 44px;margin-top:0;margin-bottom:0";
      S.carouselWrapper = wrapper;
    }
    const container = document.createElement("div");
    container.style.cssText = "position:relative;overflow:hidden;width:100%;max-height:calc(100vh - 380px);aspect-ratio:16/9;border-radius:24px;background:var(--fnos-hero-container);backdrop-filter:blur(24px) saturate(140%);-webkit-backdrop-filter:blur(24px) saturate(140%);margin:0 auto;box-shadow:none";
    const _cs = (() => {
      const v = parseInt(localStorage.getItem("fnos-carousel-style") || "4", 10);
      return v >= 1 && v <= 4 ? v : 4;
    })();
    container.setAttribute("data-fntv-carousel-style", String(_cs));
    container.style.opacity = "0";
    container.style.transition = "opacity .45s ease";
    wrapper.appendChild(container);
    S.carouselContainer = container;
    requestAnimationFrame(() => {
      container.style.opacity = "1";
    });
    if (_cs === 2) {
      buildCarouselStyle2(container, wrapper, shows, base, rebuild);
      if (!rebuild) target.appendChild(wrapper);
      return;
    }
    if (_cs === 3) {
      buildCarouselStyle3(container, wrapper, shows, base, rebuild);
      if (!rebuild) target.appendChild(wrapper);
      return;
    }
    if (_cs === 4) {
      buildCarouselStyle4(container, wrapper, shows, base, rebuild);
      if (!rebuild) target.appendChild(wrapper);
      return;
    }
    wrapper.style.display = "flex";
    wrapper.style.flexDirection = "row";
    wrapper.style.alignItems = "flex-start";
    wrapper.style.gap = "12px";
    wrapper.style.height = "";
    const track = document.createElement("div");
    track.className = "fntv-s1-track";
    track.style.cssText = "display:flex;flex-direction:column;position:absolute;top:0;left:0;width:100%;height:100%;transition:transform .8s ease-in-out";
    track.style.transform = "translateX(0)";
    container.appendChild(track);
    const posterStrip = document.createElement("div");
    posterStrip.className = "fnos-poster-strip";
    posterStrip.style.cssText = "width:150px;flex-shrink:0;height:100%;max-height:calc(100vh - 380px);overflow:hidden;display:block;padding:0 8px;background:rgba(255,255,255,.12);backdrop-filter:blur(14px) saturate(120%);-webkit-backdrop-filter:blur(14px) saturate(120%);border-radius:24px;border:none";
    wrapper.appendChild(posterStrip);
    S.carouselPosterStrip = posterStrip;
    const imgUrl = (p2, w) => {
      if (!p2) return "";
      if (p2.startsWith("http") || p2.startsWith("/v/api/")) return p2 + (w ? "?w=" + w : "");
      return `${base}/v/api/v1/${p2}` + (w ? "?w=" + w : "");
    };
    shows.forEach((show, i) => {
      const slide = document.createElement("div");
      slide.style.cssText = "width:100%;height:100%;position:relative;flex-shrink:0;display:flex;background:transparent;overflow:hidden;border-radius:inherit";
      slide.className = "fnos-slide";
      const leftEl = document.createElement("div");
      leftEl.style.cssText = "position:relative;width:80%;height:100%;overflow:hidden;flex-shrink:0;background:transparent";
      const imgEl = document.createElement("img");
      imgEl.style.cssText = "position:absolute;top:0;left:0;width:100%;height:100%;object-fit:cover;object-position:left center;z-index:1;display:none";
      leftEl.appendChild(imgEl);
      const pic = imgUrl(show.backdrop);
      const blob = show._backdropBlob;
      if (shows === S.apiShows && i === 0) log("SLIDE0 src:", (blob || pic).substring(0, 80));
      const isSlideStrm = !!show.strmTag;
      const applyLandscapeCheck = () => {
        try {
          const nw = imgEl.naturalWidth || 0, nh = imgEl.naturalHeight || 0;
          if (nw > 0 && nh > 0 && nw < nh) {
            imgEl.style.display = "none";
          } else {
            imgEl.style.display = "block";
          }
        } catch (e) {
        }
      };
      if (blob) {
        imgEl.onerror = () => {
          log("[DIAG] \u8F6E\u64AD\u4E3B\u56FE(blob\u7F13\u5B58)\u52A0\u8F7D\u5931\u8D25:", (show.title || "").substring(0, 16));
        };
        imgEl.src = blob;
        try {
          if (imgEl.complete) applyLandscapeCheck();
        } catch (e) {
        }
      } else if (!show._backdropIsPortrait) {
        fetchImageAuth(pic, { label: "slide#" + i + ":" + (show.title || "").substring(0, 10), isStrm: isSlideStrm }).then((b) => {
          if (!b) {
            if (isSlideStrm) log("[DIAG] \u8F6E\u64AD\u4E3B\u56FE fetchImageAuth \u8FD4\u56DE\u7A7A(STRM item \u6D77\u62A5\u52A0\u8F7D\u5931\u8D25):", (show.title || "").substring(0, 16), pic.substring(0, 60));
            return;
          }
          imgEl.onerror = () => {
            log("[DIAG] \u8F6E\u64AD\u4E3B\u56FE\u52A0\u8F7D\u5931\u8D25(img.onerror):", (show.title || "").substring(0, 16), "strmTag=", show.strmTag || "-", pic.substring(0, 60));
          };
          imgEl.onload = applyLandscapeCheck;
          imgEl.src = b;
          try {
            if (imgEl.complete) applyLandscapeCheck();
          } catch (e) {
          }
        });
      }
      const edgeFade = document.createElement("div");
      edgeFade.style.cssText = "position:absolute;inset:0;background:var(--fnos-hero-edge)";
      leftEl.appendChild(edgeFade);
      const cornerLogo = document.createElement("img");
      cornerLogo.className = "fnos-logo";
      cornerLogo.alt = "";
      cornerLogo.style.cssText = "position:absolute;left:28px;bottom:24px;max-width:36%;max-height:88px;width:auto;height:auto;object-fit:contain;object-position:left bottom;filter:drop-shadow(0 3px 14px rgba(0,0,0,.55));display:none;z-index:3";
      leftEl.appendChild(cornerLogo);
      slide.appendChild(leftEl);
      const rightPanel = document.createElement("div");
      rightPanel.style.cssText = "position:relative;width:20%;height:100%;flex-shrink:0;display:flex;flex-direction:column;padding:24px 22px 24px 22px;background:var(--fnos-hero-panel);backdrop-filter:blur(26px);-webkit-backdrop-filter:blur(26px);border-left:var(--fnos-hero-panel-border);overflow:hidden";
      const info = document.createElement("div");
      info.style.cssText = "position:relative;z-index:2;display:flex;flex-direction:column;gap:14px;width:100%;height:100%;overflow:hidden;opacity:0;transform:translateY(28px);transition:all .7s cubic-bezier(.16,1,.3,1) .15s";
      const totalEps = show.totalEps || 0;
      const localEps = show.localEps || 0;
      const totalSeasons = show.totalSeasons || 0;
      const localSeasons = show.localSeasons || 0;
      const year = show.year || 0;
      const rating = show.rating || 0;
      const ratingPill = rating > 0 ? `<span style="display:inline-flex;align-items:center;gap:6px;padding:6px 15px;background:linear-gradient(135deg,rgba(80,55,10,.95),rgba(50,35,5,.92));border:1px solid rgba(255,214,130,.85);border-radius:20px;color:#fff3b8;font-size:15px;font-weight:900;letter-spacing:.5px;box-shadow:0 0 16px rgba(255,180,60,.6),0 2px 4px rgba(0,0,0,.35),inset 0 1px 0 rgba(255,240,180,.4)"><svg width="15" height="15" viewBox="0 0 24 24" style="flex-shrink:0;filter:drop-shadow(0 0 4px rgba(255,210,120,.8))"><path d="M12 2l2.9 6.3 6.9.7-5.1 4.6 1.4 6.8L12 17.8 5.9 20.4l1.4-6.8L2.2 9l6.9-.7z" fill="#fff3b8"/></svg>${rating.toFixed(1)}</span>` : "";
      let epsText;
      if (show.mediaType === "movie") {
        epsText = (year ? year + " \xB7 " : "") + "\u7535\u5F71";
      } else {
        const seasons = totalSeasons || localSeasons;
        const eps = totalEps || localEps;
        if (seasons > 0 && eps > 0) epsText = `${seasons}<span style="font-size:10.5px;opacity:.85">\u5B63</span> ${eps}<span style="font-size:10.5px;opacity:.85">\u96C6</span>`;
        else if (eps > 0) epsText = `${eps}<span style="font-size:10.5px;opacity:.85">\u96C6</span>`;
        else if (seasons > 0) epsText = `${seasons}<span style="font-size:10.5px;opacity:.85">\u5B63</span>`;
        else epsText = "\u2728 \u6700\u8FD1\u66F4\u65B0";
      }
      const epsPill = `<span style="display:inline-flex;align-items:baseline;gap:3px;padding:6px 15px;background:linear-gradient(135deg,rgba(50,35,90,.95),rgba(30,20,65,.92));border:1px solid rgba(190,170,240,.75);border-radius:20px;color:#ffffff;font-size:13px;font-weight:900;letter-spacing:.5px;box-shadow:0 2px 4px rgba(0,0,0,.3),inset 0 1px 0 rgba(255,255,255,.2)">${epsText}</span>`;
      const genreArr = show.genres || [];
      const tagPill = genreArr.length ? `<span style="display:inline-flex;align-items:center;gap:5px;padding:6px 14px;background:rgba(255,255,255,.08);border:1px solid rgba(255,255,255,.18);border-radius:20px;color:var(--fnos-hero-desc);font-size:11.5px;font-weight:600;letter-spacing:1px;backdrop-filter:blur(4px);-webkit-backdrop-filter:blur(4px)">${genreArr.slice(0, 2).join(" / ")}</span>` : "";
      const pillRow = `<div style="display:flex;align-items:center;gap:8px;flex-wrap:wrap;flex-shrink:0">${ratingPill}${epsPill}${tagPill}</div>`;
      const genreHtml = genreArr.length ? `<div class="fnos-genres" style="display:flex;flex-wrap:wrap;gap:6px;flex-shrink:0">${genreArr.slice(0, 4).map((g) => `<span style="padding:3px 10px;background:rgba(255,255,255,.10);border:1px solid rgba(255,255,255,.16);border-radius:12px;font-size:11.5px;font-weight:600;color:var(--fnos-hero-desc);backdrop-filter:blur(4px);-webkit-backdrop-filter:blur(4px)">${g}</span>`).join("")}</div>` : "";
      const detailHref = "/v/" + (show.mediaType === "movie" ? "movie" : "tv") + "/" + show.id;
      info.innerHTML = `
      ${pillRow}
      <div class="fnos-title-wrap" style="display:flex;flex-direction:column;gap:10px;flex-shrink:0;justify-content:flex-start;margin-top:16px;padding-left:2px">
        <div class="fnos-title" style="font-size:clamp(28px,3.6vh,42px);font-weight:900;line-height:1.18;letter-spacing:1px;word-break:break-word;background:var(--fnos-hero-title-grad);-webkit-background-clip:text;background-clip:text;color:transparent;-webkit-text-fill-color:transparent;filter:var(--fnos-hero-title-glow)">${show.title}</div>
        ${genreHtml}
      </div>
      <div style="width:100%;height:1px;background:var(--fnos-hero-divider);margin:16px 0 14px;flex-shrink:0;border-radius:1px;opacity:.85"></div>
      <div class="fnos-desc" style="flex:1 1 auto;min-height:0;-webkit-line-clamp:5;display:-webkit-box;-webkit-box-orient:vertical;overflow:hidden;font-size:14.5px;line-height:1.75;color:var(--fnos-hero-desc);letter-spacing:.4px;font-weight:500;text-indent:2em;mask-image:linear-gradient(180deg,rgba(0,0,0,1) 80%,rgba(0,0,0,0) 100%);-webkit-mask-image:linear-gradient(180deg,rgba(0,0,0,1) 80%,rgba(0,0,0,0) 100%)">${show.desc || ""}</div>
      <div class="fnos-action">
        <a class="fnos-play" href="${detailHref}" aria-label="\u5F00\u59CB\u89C2\u770B">
          <svg width="18" height="18" viewBox="0 0 24 24" aria-hidden="true"><path d="M8 5v14l11-7z" fill="currentColor"/></svg>
          \u5F00\u59CB\u89C2\u770B
        </a>
        <a class="fnos-more" href="${detailHref}" title="\u67E5\u770B\u5206\u5B63\u8BE6\u60C5" aria-label="\u67E5\u770B\u5206\u5B63\u8BE6\u60C5">
          More
          <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M9 6l6 6-6 6"/></svg>
        </a>
      </div>`;
      rightPanel.appendChild(info);
      slide.appendChild(rightPanel);
      let _navigating = false;
      const spaNav = (href, tag) => {
        if (_navigating) {
          log(tag + " -> ignored, navigation in progress");
          return;
        }
        _navigating = true;
        log(tag + " -> SPA navigate", href);
        history.pushState({}, "", href);
        window.dispatchEvent(new PopStateEvent("popstate"));
        setTimeout(() => {
          const backBtn = !!document.querySelector('button[aria-label="\u8FD4\u56DE"]');
          const seasonRendered = !!document.querySelector('[data-id="details"]') || !!document.querySelector(".fnos-season-2col") || !!document.querySelector('a[href*="/v/person/"]');
          const _cc = S.carouselContainer;
          const homeGone = !!_cc && (!document.body.contains(_cc) || _cc.getBoundingClientRect().width === 0 || _cc.getBoundingClientRect().height === 0);
          if (!backBtn && !seasonRendered && !homeGone) {
            log(tag + " fallback -> full page nav (popstate not handled)", href);
            location.href = href;
          }
          _navigating = false;
        }, 600);
      };
      const playBtn = info.querySelector("a.fnos-play");
      const moreBtn = info.querySelector("a.fnos-more");
      if (playBtn) {
        playBtn.addEventListener("click", (e) => {
          e.preventDefault();
          playBtn.classList.add("is-loading");
          resolveSeasonHref(show).then((href) => {
            playBtn.classList.remove("is-loading");
            spaNav(href, "PLAY btn");
          });
        });
      }
      if (moreBtn) {
        moreBtn.addEventListener("click", (e) => {
          e.preventDefault();
          moreBtn.classList.add("is-loading");
          resolveSeasonHref(show).then((href) => {
            moreBtn.classList.remove("is-loading");
            spaNav(href, "MORE btn");
          });
        });
      }
      track.appendChild(slide);
      infos.push(info);
      if (show.tmdbLogo) {
        swapTitleToLogo(info, show.tmdbLogo);
      }
    });
    if (S.carouselPosterStrip && shows.length > 0) {
      let centerPoster = function(idx) {
        const strip = S.carouselPosterStrip;
        if (!strip) return;
        const target2 = pInner.children[idx];
        if (!target2) return;
        const stripH = strip.clientHeight;
        const desired = target2.offsetTop + target2.offsetHeight / 2 - stripH / 2;
        const maxScroll = Math.max(0, pInner.scrollHeight - stripH);
        const clamped = Math.min(Math.max(desired, 0), maxScroll);
        pInner.style.transform = `translateY(-${clamped}px)`;
      };
      S.carouselPosterStrip.innerHTML = "";
      const pInner = document.createElement("div");
      pInner.className = "fnos-ps-inner";
      pInner.style.cssText = "display:flex;flex-direction:column;align-items:center;gap:8px;width:100%;padding:20px 0;position:relative;transition:transform .4s ease";
      shows.forEach((show, pi) => {
        const item = document.createElement("div");
        item.style.cssText = "cursor:pointer;transition:all .3s ease;opacity:.65;transform:scale(.92)";
        item.dataset.idx = String(pi);
        const pImg = document.createElement("img");
        pImg.alt = show.title;
        const placeholderSvg = "data:image/svg+xml;utf8," + encodeURIComponent(
          '<svg xmlns="http://www.w3.org/2000/svg" width="120" height="170" viewBox="0 0 120 170"><defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="rgba(180,160,210,.45)"/><stop offset="1" stop-color="rgba(120,100,160,.45)"/></linearGradient></defs><rect width="120" height="170" rx="10" fill="url(#g)"/><g transform="translate(60 75)" fill="rgba(255,255,255,.55)"><rect x="-22" y="-30" width="44" height="60" rx="6" fill="none" stroke="rgba(255,255,255,.55)" stroke-width="2"/><circle cx="0" cy="-10" r="9" fill="rgba(255,255,255,.55)"/><path d="M-22 30 L-6 12 L8 26 L22 8 L22 30 Z" fill="rgba(255,255,255,.55)"/></g><text x="60" y="148" text-anchor="middle" font-size="11" font-family="sans-serif" fill="rgba(255,255,255,.7)" font-weight="600">\u6682\u65E0\u6D77\u62A5</text></svg>'
        );
        pImg.src = placeholderSvg;
        pImg.style.cssText = "width:120px;height:170px;object-fit:cover;border-radius:10px;box-shadow:0 2px 12px rgba(0,0,0,.18);display:block;background:rgba(200,190,220,.25)";
        pImg.onerror = () => {
          log("[DIAG] \u53F3\u4FA7\u6D77\u62A5\u6761\u52A0\u8F7D\u5931\u8D25(img.onerror):", (show.title || "").substring(0, 16), "strmTag=", show.strmTag || "-", pUrl ? pUrl.substring(0, 60) : "");
          if (pImg.src !== placeholderSvg) pImg.src = placeholderSvg;
        };
        const pUrl = imgUrl(show.poster);
        if (pUrl) {
          fetchImageAuth(pUrl, { label: "poster:" + (show.title || "").substring(0, 10), isStrm: !!show.strmTag }).then((b) => {
            if (b) pImg.src = b;
          });
        } else if (show.strmTag) {
          log("[DIAG] \u53F3\u4FA7\u6D77\u62A5\u6761\u65E0 poster URL(STRM item):", (show.title || "").substring(0, 16), "strmTag=", show.strmTag);
        }
        const pTitle = document.createElement("div");
        pTitle.style.cssText = "font-size:11.5px;font-weight:600;color:rgba(240,236,255,.95);text-align:center;margin-top:5px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;max-width:120px;line-height:1.35;letter-spacing:.3px;text-shadow:0 1px 4px rgba(0,0,0,.35)";
        pTitle.textContent = show.title;
        item.appendChild(pImg);
        item.appendChild(pTitle);
        item.addEventListener("click", () => goTo(pi));
        item.addEventListener("mouseenter", () => {
          goTo(pi);
          item.style.opacity = "1";
          item.style.transform = "scale(1)";
        });
        item.addEventListener("mouseleave", () => {
          if (pi !== currentIdx) {
            item.style.opacity = ".65";
            item.style.transform = "scale(.92)";
          }
        });
        pInner.appendChild(item);
      });
      S.carouselPosterStrip.appendChild(pInner);
      S.carouselPosterStrip._highlight = (idx) => {
        const items = pInner.children;
        for (let k = 0; k < items.length; k++) {
          const el = items[k];
          if (k === idx) {
            el.style.opacity = "1";
            el.style.transform = "scale(1.12)";
            el.style.zIndex = "2";
          } else {
            el.style.opacity = ".5";
            el.style.transform = "scale(.9)";
            el.style.zIndex = "1";
          }
        }
        centerPoster(idx);
      };
    }
    if (infos.length > 0) {
      infos[0].style.opacity = "1";
      infos[0].style.transform = "translateY(0)";
      if (S.carouselPosterStrip && S.carouselPosterStrip._highlight) S.carouselPosterStrip._highlight(0);
    }
    function goTo(idx) {
      currentIdx = idx;
      track.style.transform = `translateY(-${idx * 100}%)`;
      infos.forEach((el, j) => {
        el.style.opacity = j === idx ? "1" : "0";
        el.style.transform = j === idx ? "translateY(0)" : "translateY(20px)";
      });
      if (S.carouselPosterStrip && S.carouselPosterStrip._highlight) S.carouselPosterStrip._highlight(idx);
    }
    let timer2 = setInterval(() => goTo((currentIdx + 1) % shows.length), 6e3);
    const _onEnter = () => {
      clearInterval(timer2);
    };
    const _onLeave = () => {
      clearInterval(timer2);
      timer2 = setInterval(() => goTo((currentIdx + 1) % shows.length), 6e3);
    };
    container.addEventListener("mouseenter", _onEnter);
    container.addEventListener("mouseleave", _onLeave);
    posterStrip.addEventListener("mouseenter", _onEnter);
    posterStrip.addEventListener("mouseleave", _onLeave);
    let startY = 0, dragging = false;
    const _onDown = (e) => {
      startY = e.clientY;
      dragging = true;
    };
    const _onUp = (e) => {
      if (!dragging) return;
      dragging = false;
      const dy = e.clientY - startY;
      if (dy < -50) goTo((currentIdx + 1) % shows.length);
      else if (dy > 50) goTo((currentIdx - 1 + shows.length) % shows.length);
    };
    container.addEventListener("mousedown", _onDown);
    container.addEventListener("mouseup", _onUp);
    S.carouselCleanup = () => {
      clearInterval(timer2);
      container.removeEventListener("mouseenter", _onEnter);
      container.removeEventListener("mouseleave", _onLeave);
      posterStrip.removeEventListener("mouseenter", _onEnter);
      posterStrip.removeEventListener("mouseleave", _onLeave);
      container.removeEventListener("mousedown", _onDown);
      container.removeEventListener("mouseup", _onUp);
    };
    S.carouselResume = () => {
      if (!document.body.contains(container)) return;
      clearInterval(timer2);
      timer2 = setInterval(() => goTo((currentIdx + 1) % shows.length), 6e3);
    };
    if (!rebuild) target.appendChild(wrapper);
    autoFetchDescs(base, shows, infos);
    S.carouselInfos = infos;
    S.carouselShows = shows;
    S.carouselBase = base;
    applyTitleLogo(base, shows, infos);
    log("carousel injected");
  }

  // src/preload/plugins/embyWall/modals/patch.ts
  init_electron();

  // src/preload/plugins/embyWall/nav/scroll.ts
  (function narrowMode() {
    try {
      const orig = window.matchMedia;
      const origFn = orig.bind(window);
      window.matchMedia = (query) => {
        const mql = origFn(query);
        if (query.includes("1024")) {
          Object.defineProperty(mql, "matches", { get: () => false, configurable: true });
        }
        return mql;
      };
    } catch (e) {
    }
  })();
  var _wtsBound = /* @__PURE__ */ new WeakMap();
  function wheelToScroll() {
    if (!S.wheelHScrollEnabled) {
      document.querySelectorAll('[data-ws="1"]').forEach((e) => {
        const he = e;
        const h = _wtsBound.get(he);
        if (h) {
          he.removeEventListener("wheel", h);
          _wtsBound.delete(he);
        }
        delete he.dataset.ws;
      });
      document.querySelectorAll('[class*="semi-color-bg-arrow-mask"]').forEach((e) => {
        const el = e;
        el.style.display = "";
        el.style.opacity = "";
        el.style.pointerEvents = "";
      });
      return;
    }
    document.querySelectorAll('[class*="semi-color-bg-arrow-mask"]').forEach((e) => {
      const el = e;
      el.style.opacity = "0";
      el.style.pointerEvents = "none";
    });
    document.querySelectorAll("div,section,main").forEach((e) => {
      const he = e;
      if (he.dataset.ws === "1") return;
      const cs = getComputedStyle(he);
      if ((cs.overflowX === "scroll" || cs.overflowX === "auto") && he.scrollWidth > he.clientWidth + 2) {
        he.dataset.ws = "1";
        const handler = (ev) => {
          const r = he.getBoundingClientRect();
          if (ev.clientX < r.left || ev.clientX > r.right || ev.clientY < r.top || ev.clientY > r.bottom) return;
          if (Math.abs(ev.deltaY) < Math.abs(ev.deltaX) * 2) return;
          ev.preventDefault();
          he.scrollLeft += ev.deltaY * 1.5;
        };
        _wtsBound.set(he, handler);
        he.addEventListener("wheel", handler, { passive: false });
      }
    });
  }

  // src/preload/plugins/embyWall/detail/beautifyStyle.ts
  var STYLE_ID2 = "fnos-beautify-css";
  var HERO = ':is(.semi-always-dark[class*="h-[470px]"],.semi-always-dark[class*="min-h-[390px]"],.trim-mc__details--key-version)';
  var COL = `:has(> ${HERO}):has([data-id="details"]):has(> :nth-child(3))`;
  var SERIES_PANEL = 'div[class="relative box-border flex w-full flex-col px-[44px]"]';
  var SERIES_BTNROW = 'div[class="relative w-full"] > div[class^="mt-4 "]';
  var MOVIE_PANEL = 'div[class="relative flex w-full flex-col box-border px-[46px]"]';
  var MOVIE_BTNROW = 'div[class="relative w-full"] > div[class^="mt-4 "]';
  var MOVIE_COL = 'div[class*="mb-[46px]"][class*="flex flex-col gap-3"]:has(> div > .trim-mc__details--key-version)';
  var BEAUTIFY_CSS = `
/* ===== 0. \u8BED\u4E49\u8BBE\u8BA1 token\uFF08\u660E/\u6697\u4E24\u5957\uFF1B\u6587\u672C\u8272\u6CBF\u7528 Semi \u4E3B\u9898\u53D8\u91CF\uFF0C\u65E0\u9700\u5728\u6B64\u91CD\u590D\uFF09===== */
body.fnos-beautify{
  --fnos-accent:#0071e3;
  --fnos-hairline:rgba(0,0,0,.10);
  --fnos-hairline-soft:rgba(0,0,0,.055);
  --fnos-row-hover:rgba(0,0,0,.035);
  --fnos-panel-fill:rgba(0,0,0,.038);
  --fnos-muted:#86868b;
  --fnos-topbar-fg:rgba(255,255,255,.8);   /* \u8BE6\u60C5\u9875\u9876\u680F\u80CC\u666F\u6052\u6697(\u89C1 K \u6BB5), \u524D\u666F\u8272\u6545\u4E0D\u5206\u4E3B\u9898 */
  --fnos-backdrop-img-opacity:.30;
  --fnos-scrim-top:rgba(250,250,252,.62);
  --fnos-scrim-mid:rgba(250,250,252,.82);
  --fnos-scrim-bot:rgba(250,250,252,.92);
}
html.dark body.fnos-beautify{
  --fnos-accent:#0a84ff;
  --fnos-hairline:rgba(255,255,255,.14);
  --fnos-hairline-soft:rgba(255,255,255,.075);
  --fnos-row-hover:rgba(255,255,255,.06);
  --fnos-panel-fill:rgba(255,255,255,.07);
  --fnos-muted:#98989d;
  --fnos-topbar-fg:rgba(255,255,255,.8);   /* \u4E0E\u6D45\u8272\u540C\u503C: \u9876\u680F\u6052\u6697\u80CC\u666F\u7531\u98DE\u725B\u94FA, \u4E0E\u4E3B\u9898\u65E0\u5173 */
  --fnos-backdrop-img-opacity:.42;
  --fnos-scrim-top:rgba(10,10,12,.32);
  --fnos-scrim-mid:rgba(10,10,12,.55);
  --fnos-scrim-bot:rgba(10,10,12,.78);
}

/* ===== A. \u4E24\u680F Grid\uFF08\u4EC5 season \u9875\uFF1B\u96F6\u8282\u70B9\u642C\u8FD0\uFF0CReact-proof\uFF09===== */
body.fnos-beautify ${COL}{
  display:grid !important;
  grid-template-columns:minmax(0,60fr) minmax(0,40fr) !important;
  grid-template-rows:auto auto !important;
  column-gap:32px !important;
  row-gap:20px !important;
  align-items:start !important;
  align-content:start !important;
  width:100% !important;
  box-sizing:border-box !important;
}
/* hero \u8DE8\u5168\u5BBD(row1) */
body.fnos-beautify ${COL} > ${HERO}{ grid-area:1 / 1 / 2 / 3 !important; }
/* \u9009\u96C6\uFF1A\u5DE6\u5217 row2\uFF08\u7AD6\u5411\u5217\u8868\uFF0C\u5360 6 \u6210\uFF09 */
body.fnos-beautify ${COL} > :nth-child(2){ grid-area:2 / 1 / 3 / 2 !important; min-width:0 !important; }
/* \u6F14\u804C\u4EBA\u5458 + \u6CE8\u5165\u7684\u5267\u96C6\u4FE1\u606F\u5361\uFF1A\u53F3\u5217 row2\uFF08\u5360 4 \u6210\uFF0C\u9876\u90E8\u5BF9\u9F50\uFF09 */
body.fnos-beautify ${COL} > :nth-child(3){ grid-area:2 / 2 / 3 / 3 !important; min-width:0 !important; }
/* \u53F3\u5217\u6E05\u6846\uFF1A\u539F\u751F\u5BB9\u5668\u82E5\u5E26 border/\u5E95\u8272/\u9634\u5F71\uFF0C\u4F1A\u4E0E\u5361\u5185\u5206\u9694\u7EBF\u62FC\u51FA\u300C\u534A\u95ED\u5408\u6846\u300D\u2192 \u4E00\u5F8B\u62B9\u6389\u3002
   \u552F\u4E00\u8C41\u514D .fnos-beautify-card\uFF08\u6211\u4EEC\u6CE8\u5165\u7684 TMDB \u4FE1\u606F\u5361\uFF09\uFF1A\u7528\u6237\u8981\u6C42\u53F3\u680F\u300C\u53EA\u8981\u4E00\u4E2A\u5927\u7684\u5BB9\u5668\u5305\u8D77\u6765\u300D\uFF0C
   \u90A3\u4E2A\u5BB9\u5668\u5C31\u662F\u5B83\u3002\u82E5\u4E0D\u8C41\u514D\uFF0C\u8FD9\u6761\u89C4\u5219\u7684\u7279\u5F02\u6027(COL \u7684 :has \u94FE + body.fnos-beautify = 0,5,1)\u4F1A\u538B\u8FC7
   I \u6BB5\u5361\u672C\u8EAB\u7684 (0,1,0)\uFF0C\u73BB\u7483\u6A21\u5F0F\u5173\u95ED\u65F6\u5361\u4F1A\u88AB\u6253\u6210\u5168\u900F\u660E \u2192 \u4E00\u4E2A\u5BB9\u5668\u90FD\u4E0D\u5269\u3002
   \u540C\u7406\uFF0C\u8C41\u514D\u8D70 :not() \u8BA9\u9009\u62E9\u5668\u6839\u672C\u4E0D\u5339\u914D\uFF0C\u800C\u4E0D\u662F\u518D\u5199\u4E00\u6761\u66F4\u9AD8\u7279\u5F02\u6027\u7684\u89C4\u5219\u53BB\u5BF9\u6297\u3002 */
body.fnos-beautify ${COL} > :nth-child(3),
body.fnos-beautify ${COL} > :nth-child(3) > *:not(.fnos-beautify-card){
  background:transparent !important;
  border:none !important; box-shadow:none !important;
}
/* \u539F\u751F\u300C\u94FE\u63A5\uFF1AIMDB\u94FE\u63A5\u300D\u533A\u5757\uFF1A\u9690\u85CF\uFF08\u7528\u6237\u660E\u786E\u8981\u6C42\u53BB\u6389\uFF09\u3002
   \u5B9E\u673A DOM(\u76D7\u5893\u738B\u5B63\u9875)\uFF1A\u5B83\u662F\u5185\u5BB9\u5217\u7B2C 4 \u4E2A\u5B50\u8282\u70B9 DIV.box-border.w-full.px-[46px]\uFF0C
   \u5185\u90E8\u53EA\u6709\u4E00\u4E2A a[href*=imdb.com/title/]\uFF0C\u6CA1\u6709 person \u94FE\u63A5\u3002
   \u26A0 \u53CC\u4FDD\u9669\u7F3A\u4E00\u4E0D\u53EF\uFF1A\u53EA\u6309 nth-child(4) \u4F1A\u5728\u67D0\u4E9B\u5B63\u9875\u5C11\u4E00\u4E2A\u8282\u70B9\u65F6\u8BEF\u4F24\u522B\u7684\u4E1C\u897F\uFF1B
     \u53EA\u6309\u300C\u542B imdb \u94FE\u63A5\u300D\u5219\u53EF\u80FD\u547D\u4E2D\u6F14\u804C\u4EBA\u5458\u533A\u91CC\u7684\u5916\u94FE\u3002\u4E24\u6761\u90FD\u8981\u6EE1\u8DB3\u300C\u6709\u5916\u94FE \u4E14 \u65E0\u4EBA\u7269\u94FE\u63A5\u300D\u3002
   \u26A0 \u7528 display:none \u800C\u4E0D\u662F\u5220\u8282\u70B9\uFF1A\u8282\u70B9\u5F52 React \u6240\u6709\uFF0C\u5220\u4E86\u4F1A\u5728\u4E0B\u6B21\u91CD\u6E32\u67D3\u65F6\u70B8\uFF1B
     \u4E14 collectNativeImdb() \u9760 querySelectorAll('a') \u53D6 IMDb \u505A\u56DE\u9000\uFF0Cdisplay:none \u4E0D\u5F71\u54CD\u5B83\u3002
   \u26A0 grid-template-rows \u5FC5\u987B\u540C\u6B65\u6536\u6210\u4E24\u884C(auto auto)\uFF1A\u7559\u7B2C\u4E09\u884C\u7684\u8BDD\uFF0C\u9690\u85CF\u540E\u4F1A\u591A\u51FA\u4E00\u6761 20px row-gap\u3002 */
body.fnos-beautify ${COL} > :nth-child(4):has(a[href*="imdb.com"], a[href*="themoviedb.org"]):not(:has(a[href*="/v/person/"])),
body.fnos-beautify ${COL} > div[class*="px-[46px]"]:has(a[href*="imdb.com"], a[href*="themoviedb.org"]):not(:has(a[href*="/v/person/"])){
  display:none !important;
}

/* ===== A2. \u4E24\u680F\u5185\u5BB9\u5165\u573A\u8FC7\u6E21\uFF08lc-1011\uFF0C\u8F7B\u5FAE\uFF09=====
   \u7F8E\u5316\u5957\u7528\u77AC\u95F4(settle \u65F6 body.fnos-beautify \u6302\u4E0A, \u4E24\u680F Grid \u540C\u65F6\u751F\u6548)\u7ED9\u9009\u96C6\u5217/\u53F3\u680F\u4E00\u4E2A
   \u8F7B\u5FAE\u6DE1\u5165\u4E0A\u79FB, \u4E0E N \u6BB5\u7CFB\u5217\u9875\u9762\u677F(fnos-series-panel-in)\u540C\u4E00\u624B\u611F; TMDB \u5361\u662F settle \u540E\u5F02\u6B65
   \u63D2\u5165\u7684\u65B0\u8282\u70B9, \u6302\u8F7D\u65F6\u5404\u81EA\u64AD\u653E\u3002\u4EC5 opacity+translateY(\u5408\u6210\u5668\u5C5E\u6027, \u4E0D\u89E6\u53D1\u5E03\u5C40);
   teardown \u6458 body class \u2192 \u518D\u8FDB\u8BE6\u60C5\u9875\u91CD\u653E, \u6BCF\u6B21\u5BFC\u822A\u6070\u597D\u4E00\u6B21, \u96F6\u5E38\u9A7B\u5F00\u9500\u3002
   \u26A0 \u4E0D\u52A8 hero(row1): veil \u5DF2\u6709\u9875\u9762\u7EA7\u8FC7\u6E21, \u518D\u53E0\u4F1A\u663E\u62D6\u6C93\u3002 */
@media (prefers-reduced-motion: no-preference){
  body.fnos-beautify ${COL} > :nth-child(2),
  body.fnos-beautify ${COL} > :nth-child(3){
    animation:fnos-series-panel-in .42s cubic-bezier(.22,.61,.36,1) both;
  }
  body.fnos-beautify ${COL} > :nth-child(3){ animation-delay:.06s; }
  body.fnos-beautify ${COL} .fnos-beautify-card{
    animation:fnos-series-panel-in .45s cubic-bezier(.22,.61,.36,1) both;
  }
}

/* ===== B. \u9875\u9762\u80CC\u666F\u900F\u660E\u5316\uFF1A\u8BA9\u6CE8\u5165\u7684\u5168\u5C4F\u5E95\u56FE\u900F\u51FA\uFF08\u4EC5\u8BE6\u60C5\u9875 body.fnos-beautify \u751F\u6548\uFF09===== */
body.fnos-beautify [class*="bg-[var(--semi-color-bg-1)]"]{ background-color:transparent !important; }

/* ===== C. \u5BFC\u822A\u680F\u6C89\u6D78\u900F\u660E ===== */
body.fnos-beautify div.relative.z-20.flex.items-center.justify-between.px-11.py-5{
  background:transparent !important;
  backdrop-filter:none !important;
  -webkit-backdrop-filter:none !important;
  box-shadow:none !important;
  border:none !important;
}

/* ===== D. \u9009\u96C6\uFF1A\u6A2A\u5411\u6EDA\u52A8 \u2192 Apple TV+ \u5F0F\u7AD6\u5411\u884C\uFF08CSS-only\uFF0C\u96F6\u8282\u70B9\u642C\u8FD0\uFF09=====
   \u539F\u751F\u7ED3\u6784: .ms-container[!overflow-x-scroll whitespace-nowrap] > .flex.w-max > [data-id=details]
             \u6BCF\u5F20\u5361 = .relative.flex.flex-col.w-[260px].max-h-[260px]\uFF083 \u5B50\uFF1B\u6D77\u62A5\u5F0F\uFF0C\u7F29\u7565\u56FE\u5728\u9876\uFF09
   \u76EE\u6807: \u5217\u8868\u7AD6\u6392\uFF1B\u6BCF\u884C = 180px 16:9 \u7F29\u7565\u56FE(\u5DE6\uFF0C\u9996\u5B50\u8282\u70B9) + \u6587\u672C(\u53F3\uFF0C\u5176\u4F59\u5B50\u8282\u70B9\u81EA\u52A8\u5806\u53E0)\u3002
   \u26A0 \u57511(lc-982 \u5B9E\u6D4B): \u672C\u6BB5\u6BCF\u6761\u89C4\u5219\u90FD\u5FC5\u987B\u7528\u300C> :nth-child(2)\u300D\u6536\u7A84\u5230\u9009\u96C6\u533A\u3002
     \u53F3\u680F\u300C\u6F14\u804C\u4EBA\u5458\u300D\u7684\u6A2A\u6ED1\u5BB9\u5668\u5E26\u5B8C\u5168\u76F8\u540C\u7684 .ms-container[overflow-x-scroll] > .w-max \u7ED3\u6784\uFF0C
     \u5199\u6210 COL \u540E\u4EE3\u9009\u62E9\u5668\u4F1A\u628A\u6F14\u5458\u4E00\u8D77\u6539\u6210\u7AD6\u6392(\u5355\u4E2A\u7AD6\u5411\u6392\u5217)\u3002
   \u26A0 \u57512: img \u89C4\u5219\u5FC5\u987B\u9650\u5B9A\u5728\u300C> :first-child img\u300D(\u7F29\u7565\u56FE\u5185)\u3002\u5199\u6210\u300C[data-id=details] img\u300D
     \u4F1A\u628A\u6E05\u6670\u5EA6\u89D2\u6807/\u64AD\u653E\u6309\u94AE\u7B49\u5C0F\u56FE\u4E5F\u5F3A\u5236\u62C9\u6210 16:9 \u6EE1\u5BBD\u3002
   \u26A0 \u57513: \u672C\u6587\u4EF6 CSS \u6574\u4F53\u662F\u53CD\u5F15\u53F7\u6A21\u677F\u5B57\u7B26\u4E32\uFF0C\u6CE8\u91CA\u91CC\u7EDD\u4E0D\u80FD\u51FA\u73B0\u53CD\u5F15\u53F7\uFF0C\u5426\u5219\u6A21\u677F\u63D0\u524D\u95ED\u5408(tsc TS1109)\u3002 */
/* \u9009\u96C6\u533A(nth-child 2)\u53CA\u5176\u76F4\u63A5 .relative \u5305\u88F9\u5C42\uFF1A\u539F\u751F\u4E3A\u5B9A\u9AD8\u6A2A\u6ED1\u5E26\uFF0C\u53EF\u80FD\u5E26 overflow/max-h
   \u4F1A\u88C1\u6389\u7AD6\u6392\u540E\u53D8\u9AD8\u7684\u5217\u8868 \u2192 \u5F3A\u5236 auto \u9AD8\u5EA6 + visible\uFF0C\u8BA9\u5217\u8868\u81EA\u7136\u5C55\u5F00\u3001\u9875\u9762\u6B63\u5E38\u6EDA\u52A8\u3002 */
body.fnos-beautify ${COL} > :nth-child(2),
body.fnos-beautify ${COL} > :nth-child(2) > .relative{
  height:auto !important; max-height:none !important; overflow:visible !important;
}
body.fnos-beautify ${COL} > :nth-child(2) .ms-container[class*="overflow-x-scroll"]{
  overflow:visible !important;
  white-space:normal !important;
  max-height:none !important; height:auto !important;
  padding:0 44px !important;   /* \u4E0E\u300C\u9009\u96C6\u300D\u6807\u9898 px-11(44px) \u5DE6\u53F3\u5BF9\u9F50 */
}
body.fnos-beautify ${COL} > :nth-child(2) .ms-container[class*="overflow-x-scroll"] > [class*="w-max"]{
  display:flex !important; flex-direction:column !important;
  width:100% !important; height:auto !important; gap:0 !important;
}
body.fnos-beautify ${COL} > :nth-child(2) [data-id="details"]{
  display:grid !important;
  grid-template-columns:180px minmax(0,1fr) !important;
  grid-auto-rows:min-content !important;
  align-items:center !important;
  gap:3px 18px !important;
  width:100% !important; max-width:none !important;
  height:auto !important; min-height:0 !important; max-height:none !important;
  padding:14px 0 !important;
  white-space:normal !important;
  background:transparent !important;
  border:none !important; box-shadow:none !important;
  border-radius:12px !important;
  transition:background .2s ease !important;
}
/* \u7F29\u7565\u56FE = \u5361\u7247\u9996\u5B50\u8282\u70B9\uFF08\u539F\u751F div.rounded-lg.relative.mb-3.flex.h-[146px].w-full.shrink-0.overflow-hidden\uFF09
   \u2192 \u56FA\u5B9A\u5DE6\u5217\u5E76\u8DE8\u884C\u5C45\u4E2D\uFF1B\u5176\u4F59\u6587\u672C\u5B50\u8282\u70B9\u7531 Grid \u81EA\u52A8\u6D41\u5165\u53F3\u5217\u9010\u884C\u5806\u53E0\u3002
   \u26A0 \u584C\u9677\u5751(lc-986, \u7528\u6237\u5B9E\u673A DOM \u5B9E\u8BC1): \u8FD9\u4E2A\u5BB9\u5668**\u5185\u90E8\u6CA1\u6709\u4EFB\u4F55\u5728\u6587\u6863\u6D41\u91CC\u6491\u9AD8\u7684\u4E1C\u897F**\u2014\u2014
     \xB7 \u56FE\u7247\u94FE div.box-border > div.relative.size-full > div.size-full > picture > img \u4E2D\uFF0C
       picture/img \u5E26\u5185\u8054 position:absolute + width/height:100%\uFF08absolute \u4E0D\u53C2\u4E0E\u7236\u9AD8\u8BA1\u7B97\uFF09\uFF0C
       \u4E2D\u95F4\u5C42\u662F size-full = height:100%\uFF0C\u7236\u9AD8\u4E3A auto \u65F6\u767E\u5206\u6BD4\u89E3\u6790\u4E0D\u51FA\u6765 \u2192 0\uFF1B
     \xB7 \u53E6\u5916\u4E09\u4E2A\u76F4\u63A5\u5B50\u8282\u70B9(\u89C2\u770B\u8FDB\u5EA6\u6761 / \u5E95\u90E8\u6E10\u53D8\u5C42 / hover overlay)\u5168\u662F absolute\u3002
     \u6240\u4EE5\u4E00\u65E6\u7528 height:auto \u6E05\u6389\u539F\u751F h-[146px]\uFF0C\u5BB9\u5668\u5C31\u584C\u6210 border \u7684\u7EA6 2px =\u300C\u7EC6\u6210\u4E00\u6761\u7EBF\u300D\u3002
     \u7ED9\u5185\u90E8 img \u8865 aspect-ratio \u4E5F\u6551\u4E0D\u4E86\uFF1A\u5B83\u7684\u5185\u8054 position:absolute \u6CA1\u88AB\u8986\u76D6\uFF0Cabsolute \u6491\u4E0D\u5F00\u7236\u7EA7\u3002
   \u6B63\u89E3\uFF1A\u4E0D\u7ED9 height\uFF0C\u7ED9\u5BB9\u5668 aspect-ratio\u3002width \u5DF2\u5B9A 180px \u2192 \u81EA\u52A8\u7B97\u51FA 101.25px\uFF0C
     \u5185\u90E8 absolute \u94FE\u7684 height:100% \u968F\u4E4B\u6709\u4E86\u786E\u5B9A\u53C2\u7167 \u2192 \u56FE\u7247\u6B63\u5E38\u586B\u6EE1\u3002
   (\u539F\u751F h-[146px] \u672C\u5C31\u662F 260px \u5BBD\u7684 16:9: 260\xD79/16=146.25 \u2192 16/9 \u662F\u8FD8\u539F\u539F\u751F\u6BD4\u4F8B\uFF0C\u4E0D\u662F\u65B0\u53D1\u660E\u3002) */
body.fnos-beautify ${COL} > :nth-child(2) [data-id="details"] > :first-child{
  grid-column:1 !important; grid-row:1 / span 3 !important;
  align-self:center !important; justify-self:start !important;
  width:180px !important; max-width:180px !important;
  height:auto !important; min-height:0 !important; max-height:none !important;
  aspect-ratio:16 / 9 !important;
  margin:0 !important;              /* \u539F\u751F mb-3 \u4F1A\u5728 Grid \u5355\u5143\u91CC\u989D\u5916\u9876\u51FA 12px */
  position:relative !important;
  border-radius:10px !important;
  /* \u9634\u5F71\u6253\u5728\u5BB9\u5668\u4E0A\uFF1A\u5BB9\u5668\u81EA\u5E26 overflow-hidden\uFF0C\u6253\u5728\u5185\u90E8 img \u4E0A\u4F1A\u88AB\u81EA\u5DF1\u88C1\u6389 */
  box-shadow:0 2px 12px rgba(0,0,0,.16) !important;
}
/* \u7F29\u7565\u56FE\u672C\u4F53 img\uFF1A\u539F\u751F\u5DF2\u5E26\u5185\u8054 position:absolute + width/height:100% \u4E0E object-cover\uFF0C
   **\u5C3A\u5BF8\u4EC0\u4E48\u90FD\u4E0D\u7528\u6539**\uFF0C\u53EA\u52A0 hover \u8FC7\u6E21\u3002
   \u26A0 \u522B\u5199 width/height/aspect-ratio\uFF1Aheight:auto \u4F1A\u5E9F\u6389 absolute \u7684 100% \u586B\u6EE1\uFF0C\u56FE\u7247\u4F1A\u6309\u56FA\u6709\u6BD4\u4F8B\u4E71\u7A9C\u3002
   \u26A0 \u5FC5\u987B\u7528 picture \u6536\u7A84\uFF1A\u5BB9\u5668\u5185\u8FD8\u6709\u6E05\u6670\u5EA6\u6807\u8BC6\u4F4D\u56FE(data:image/png;base64)\u7B49\u5C0F\u56FE\uFF0C
     \u5199\u6210\u300C> :first-child img\u300D\u4F1A\u628A\u5B83\u4EEC\u4E00\u8D77\u62C9\u6210 16:9 \u6EE1\u5BBD\u5E76\u5957\u4E0A\u5706\u89D2\u9634\u5F71(lc-983 \u5B9E\u9645\u53D1\u751F\u8FC7)\u3002 */
body.fnos-beautify ${COL} > :nth-child(2) [data-id="details"] > :first-child picture img{
  transition:transform .34s cubic-bezier(.25,.1,.25,1) !important;
}
/* \u5E95\u90E8\u6E10\u53D8\u5C42\u539F\u751F h-[76px] \u914D 146px \u5BB9\u5668 \u2248 52%\uFF1B\u5BB9\u5668\u7F29\u5230 101px \u540E\u4E0D\u52A8\u5B83\u5C31\u4F1A\u76D6\u4F4F 3/4 \u7F29\u7565\u56FE
   (\u5E95\u90E8\u4E00\u7247\u6B7B\u9ED1)\u3002\u7B49\u6BD4\u7F29\u5230 52px \u4FDD\u6301\u539F\u751F\u89C2\u611F\u3002\u6E05\u6670\u5EA6\u6807\u8BC6\u5728 bottom-2.5\uFF0C\u4E0D\u53D7\u5F71\u54CD\u3002 */
body.fnos-beautify ${COL} > :nth-child(2) [data-id="details"] > :first-child [class*="bg-gradient-to-t"]{
  height:52px !important;
}
/* \u884C\u95F4\u53D1\u4E1D\u5206\u9694\uFF08\u76F8\u90BB\u5361\uFF09+ \u60AC\u505C\u5FAE\u5E95\u8272 & \u7F29\u7565\u56FE\u5FAE\u653E\u5927\uFF08\u514B\u5236\uFF0C\u65E0 lift/\u65E0\u5927\u9634\u5F71\uFF09 */
body.fnos-beautify ${COL} > :nth-child(2) [data-id="details"] + [data-id="details"]{
  border-top:1px solid var(--fnos-hairline-soft) !important;
}
body.fnos-beautify ${COL} > :nth-child(2) [data-id="details"]:hover{ background:var(--fnos-row-hover) !important; }
body.fnos-beautify ${COL} > :nth-child(2) [data-id="details"]:hover > :first-child picture img{ transform:scale(1.035) !important; }

/* [lc-1049] \u9690\u85CF\u539F\u751F\u6A2A\u6ED1\u7FFB\u9875\u7BAD\u5934\uFF08Semi ScrollList \u7684 [class*="semi-color-bg-arrow-mask"] \u63A9\u819C\u5C42\uFF09\u3002
   \u7528\u6237\u62A5\u969C\uFF1A\u9009\u96C6\u5217\u8868(\u96C6\u6570\u636E)\u4E0E\u5267\u96C6\u4FE1\u606F\u5361\u4E4B\u95F4\u6709\u4E2A\u300C\u9875\u9762\u5207\u6362\u6807\u7B7E\u300Dhover \u65F6\u77ED\u6682\u95EA\u73B0 \u2014\u2014 \u90A3\u662F\u539F\u751F
   \u6A2A\u6ED1\u5E26\u7684\u53F3\u7F18\u7FFB\u9875\u7BAD\u5934\uFF1A\u7AD6\u6392\u6539\u9020\u540E\u6A2A\u6ED1\u5E26\u5DF2\u4E0D\u5B58\u5728\uFF0C\u7BAD\u5934\u6210\u4E3A\u60AC\u5728\u4E24\u5BB9\u5668\u4E4B\u95F4\u7684\u6E38\u9B42\uFF08Semi \u539F\u751F
   opacity \u60AC\u505C\u903B\u8F91\u8BA9\u5B83\u53EA\u5728\u9F20\u6807\u7ECF\u8FC7\u65F6\u77ED\u6682\u663E\u5F62\uFF09\u3002
   wheelToScroll \u53EA\u5728\u300C\u6EDA\u8F6E\u6A2A\u5411\u6EDA\u52A8\u300D\u5F00\u5173\u5F00\u542F\u65F6\u4EE5\u884C\u5185 opacity:0 \u89C6\u89C9\u9690\u85CF\u5B83\u4EEC\uFF08\u7EDD\u4E0D\u78B0 display\uFF0C
   \u6015\u7834\u574F\u539F\u751F\u6062\u590D\u903B\u8F91\uFF09\uFF1B\u800C\u7F8E\u5316\u7AD6\u6392\u540E\u6574\u4E2A COL \u5185\u5DF2\u65E0\u4EFB\u4F55\u5408\u6CD5\u6A2A\u6ED1\u5E26 \u2192 \u6309\u7F8E\u5316\u4F5C\u7528\u57DF\u76F4\u63A5 display:none
   \u5373\u53EF"\u5220\u6389"\u3002\u5173\u7F8E\u5316 = body class \u6458\u9664 \u2192 \u89C4\u5219\u5931\u6548\uFF0C\u539F\u751F\u7BAD\u5934\u5B8C\u6574\u8FD8\u539F\uFF1B\u4E24\u8005\u4E92\u4E0D\u51B2\u7A81\uFF08CSS !important
   \u538B\u8FC7 wheelToScroll \u7684\u884C\u5185\u975E\u91CD\u8981\u58F0\u660E\uFF0C\u884C\u5185\u6E05\u4E0D\u6389\u4E5F\u4E0D\u788D\u4E8B\uFF09\u3002\u6F14\u804C\u4EBA\u5458\u6A2A\u6ED1\u5E26\u540C\u75C5\u540C\u6CBB\uFF08lc-1034
   \u7AD6\u6392\u6539\u9020\u540E\u5176\u7BAD\u5934\u540C\u4E3A\u6B8B\u7559\uFF09\u3002 */
body.fnos-beautify ${COL} [class*="semi-color-bg-arrow-mask"]{
  display:none !important;
}

/* ===== E. \u6F14\u804C\u4EBA\u5458 / \u4EBA\u7269\u9879\uFF1A\u53BB lift\uFF0C\u4EC5\u900F\u660E\u5EA6\u53CD\u9988\uFF08\u53F3\u5217\u539F\u751F\u6A2A\u6ED1\uFF0C\u4FDD\u6301\u4E0D\u52A8\uFF09===== */
body.fnos-beautify a[href*="/v/person/"]{
  border-radius:14px !important;
  transition:opacity .2s ease !important;
}
body.fnos-beautify a[href*="/v/person/"]:hover{ opacity:.8 !important; }
body.fnos-beautify a[href*="/v/person/"] img{ border-radius:12px !important; }

/* ===== E2. \u6F14\u804C\u4EBA\u5458\u7CBE\u4FEE\uFF08lc-1020\uFF0C\u6309\u5B9E\u673A DOM \u5BF9\u9F50\uFF09\uFF1A\u4E0E\u53F3\u680F\u4FE1\u606F\u5361\u540C\u4E00\u5957\u6392\u7248\u8BED\u8A00 =====
   \u539F\u751F\u5F62\u6001\uFF1A16px \u5927\u5B57\u6807\u9898 + \u5E38\u9A7B\u6A2A\u5411\u6EDA\u52A8\u6761 + 16px \u4EBA\u540D\uFF0C\u4E0E\u4E0A\u65B9\u78E8\u7802\u4FE1\u606F\u5361\u7684 11px \u5C0F\u6807\u7B7E
   \u5C42\u7EA7\u8BED\u8A00\u4E0D\u4E00\u81F4\uFF08\u7528\u6237\u8981\u6C42\u6F14\u5458\u4FE1\u606F\u5C55\u793A\u8D34\u5408\u6574\u4F53\u6837\u5F0F\uFF09\u3002\u6536\u655B\u4E3A\uFF1A\u5C0F\u53F7\u5F31\u5316\u5206\u533A\u6807\u7B7E /
   \u5934\u50CF\u65E0\u63CF\u8FB9\u65E0\u6295\u5F71\uFF08lc-1038 \u7528\u6237\u8981\u6C42\u53BB\u6389\u67D4\u6295\u5F71\uFF09/ \u60AC\u6D6E\u8F7B\u62AC\u5347 / \u9690\u85CF\u6EDA\u52A8\u6761\u3002
   \u5B9E\u673A\u7ED3\u6784\uFF1A\u5BBF\u4E3B COL>nth-child(3) \u5185 p.semi-typography(\u6807\u9898) + .ms-container(\u6A2A\u6ED1) >
   a[href*=/v/person/] > div.size-[90px].rounded-full(\u5934\u50CFwrapper,\u539F\u751Ftransition-all) + p \u540D\u5B57(text-base) + p \u89D2\u8272(text-xs)\u3002
   \u6CE8\uFF1ATMDB \u5361\u4E5F\u63D2\u5728\u672C\u5BBF\u4E3B\u9876\u90E8\uFF0C\u4F46\u5176 HTML \u5168\u90E8\u7528 .fnos-showinfo__* \u7C7B\u3001\u65E0 p.semi-typography\uFF0C\u4E92\u4E0D\u8BEF\u4F24\u3002 */
/* \u2460 \u5206\u533A\u6807\u9898\u300C\u6F14\u804C\u4EBA\u5458\u300D\uFF1A16px \u5927\u5B57 \u2192 12px \u5F31\u5316\u5B57\u8DDD\u6807\u7B7E\uFF08\u4E0E\u4FE1\u606F\u5361 block label \u540C\u5C42\u7EA7\uFF09 */
body.fnos-beautify ${COL} > :nth-child(3) p.semi-typography{
  font-size:12px !important; letter-spacing:.14em !important;
  color:var(--fnos-ui-sub) !important; font-weight:500 !important;
}
body.fnos-beautify ${COL} > :nth-child(3) p.semi-typography strong,
body.fnos-beautify ${COL} > :nth-child(3) p.semi-typography span{
  font-size:inherit !important; color:inherit !important;
  font-weight:inherit !important; letter-spacing:inherit !important;
}
/* \u2461 \u9690\u85CF\u6A2A\u6ED1\u6EDA\u52A8\u6761\uFF08\u65E0\u8FB9\u6846\u65E0\u7EBF\u6761\uFF1B\u6EDA\u8F6E/\u89E6\u63A7\u677F\u6A2A\u6ED1\u4ECD\u53EF\u7528\uFF09 */
body.fnos-beautify ${COL} > :nth-child(3) .ms-container{ scrollbar-width:none !important; }
body.fnos-beautify ${COL} > :nth-child(3) .ms-container::-webkit-scrollbar{
  width:0 !important; height:0 !important; display:none !important;
}
/* \u2461b [lc-1036] \u6F14\u804C\u4EBA\u5458\u6539**\u7AD6\u5411\u5217\u8868**\uFF08\u7528\u6237\u6307\u5B9A\uFF1A\u5355\u4E2A\u6A2A\u5411\u5C55\u793A\u3001\u4E0D\u8981\u65B9\u6846\u3001\u6BCF\u884C\u95F4\u5FAE\u5C0F\u7EC6\u7EBF\uFF09\uFF1A
   \u539F\u751F .ms-container \u5B9A\u9AD8\u6A2A\u6ED1\u5E26\u5168\u90E8\u89E3\u9664\uFF08auto \u9AD8/overflow visible/white-space normal/\u53BB pl-44\uFF09\uFF0C
   \u5185\u5BB9\u884C\u6539\u5757\u7EA7\u5806\u53E0\u2014\u2014\u6BCF\u4E2A\u6F14\u5458\u4E00\u884C\uFF1A\u5934\u50CF(56px \u5706) \u5DE6 + \u540D\u5B57/\u9970\u6F14\u89D2\u8272\u6A2A\u6392 + \u53F3\u7F18\u8865\u5145\u4FE1\u606F\u69FD\uFF0C
   \u884C\u4E0E\u884C\u4E4B\u95F4 hairline \u7EC6\u7EBF\uFF08--fnos-hairline-soft \u968F\u660E\u6697\u4E3B\u9898\uFF09\u3002\u5BB9\u5668\u540C\u65F6\u662F TMDB \u5361\u5BBF\u4E3B\uFF0C
   \u5217\u8868\u6491\u9AD8\u540E\u5361\u968F\u4E4B\u53D8\u9AD8\uFF08\u5185\u90E8\u6EDA\u52A8\uFF09\u3002 */
body.fnos-beautify ${COL} > :nth-child(3) .ms-container{
  height:auto !important; max-height:none !important;
  overflow:visible !important;
  white-space:normal !important;
  padding-left:0 !important; padding-right:0 !important;
}
/* \u26A0 [lc-1036] \u53EA\u6536\u7A84\u5230\u300C\u884C wrapper\u300D\u5C42\uFF08.ms-container > div > div.group\uFF09\uFF1A
   \u5934\u50CF div \u7C7B\u540D\u91CC\u4E5F\u5E26 group-hover: \u5DE5\u5177\u7C7B\uFF0C\u5BBD\u5339\u914D div[class*="group"] \u4F1A\u8FDE\u5934\u50CF\u4E00\u8D77
   width/height:auto !important\uFF0C\u4E0E \u2462 \u7684 56px \u6253\u6210 important \u5BF9 important\u3002
   wrapper \u539F\u751F w-[120px] h-[145px]\uFF08120x145 \u7AD6\u5361\uFF09\u9700\u5728\u6B64\u89E3\u9664\u6210\u884C\u5BBD\u3002 */
body.fnos-beautify ${COL} > :nth-child(3) .ms-container > div > div[class*="group"]{
  width:auto !important; height:auto !important; max-width:none !important;
  flex:0 0 auto !important;
}
body.fnos-beautify ${COL} > :nth-child(3) .ms-container > div{
  display:block !important;
  width:100% !important; max-width:none !important; height:auto !important;
  overflow:visible !important;
}
/* \u2462 \u884C\u5E03\u5C40\uFF1A\u5934\u50CF\u5DE6 + \u540D\u5B57/\u9970\u6F14\u6A2A\u6392 + \u7EC6\u7EBF\u5206\u9694\uFF1B\u60AC\u6D6E\u8F7B\u5FAE\u5E95\u8272\uFF08\u65E0\u65B9\u6846\uFF09\u3002
   \u26A0 [lc-1036] \u7EC6\u7EBF\u6302\u5728 a \u4E0A\u65F6 :last-of-type \u4F1A\u5168\u91CF\u547D\u4E2D\u2014\u2014\u6BCF\u4E2A a \u90FD\u662F\u81EA\u5DF1 wrapper
   \uFF08div.group\uFF09\u91CC\u552F\u4E00\u7684 a\uFF0C12 \u884C\u8FB9\u6846\u5168\u88AB\u300C\u672B\u884C\u8C41\u514D\u300D\u6390\u6389\u3002\u672B\u884C\u8C41\u514D\u5FC5\u987B\u6309 wrapper
   \u5C42\u7EA7\uFF08div:last-child > a\uFF09\u8868\u8FBE\u3002 */
body.fnos-beautify ${COL} > :nth-child(3) a[href*="/v/person/"]{
  display:flex !important; flex-direction:row !important; align-items:center !important;
  width:100% !important; padding:9px 12px 9px 4px !important; box-sizing:border-box !important;
  background:transparent !important; border-radius:0 !important;
  border-bottom:1px solid var(--fnos-hairline-soft, rgba(128,128,128,.14)) !important;
  transition:background .18s ease !important;
}
body.fnos-beautify ${COL} > :nth-child(3) a[href*="/v/person/"]:hover{
  background:var(--semi-color-fill-0) !important;
}
body.fnos-beautify ${COL} > :nth-child(3) .ms-container > div > div[class*="group"]:last-child > a[href*="/v/person/"]{
  border-bottom:none !important;
}
body.fnos-beautify ${COL} > :nth-child(3) a[href*="/v/person/"] > div:first-of-type{
  width:56px !important; height:56px !important;
  margin:0 14px 0 0 !important;   /* \u6E05\u6389\u539F\u751F mx-auto\uFF08\u5934\u50CF\u968F\u884C\u5185\u5BB9\u957F\u77ED\u6C34\u5E73\u6F02\u79FB\uFF09+ mb-2.5 */
  flex-shrink:0 !important;
  /* [lc-1038] \u5934\u50CF\u6295\u5F71\u5DF2\u53BB\u6389\uFF08\u7528\u6237\u62A5\uFF1A\u6F14\u5458\u5217\u8868\u5DE6\u4E0B\u89D2\u9634\u5F71\u4E0D\u597D\u770B\uFF09\u2014\u2014E2 \u521D\u7248\u7684
     \u300C\u67D4\u6295\u5F71\u66FF\u4EE3\u63CF\u8FB9\u300D\u5728\u6D45\u8272\u4E3B\u9898\u4E0B\u6BCF\u9897\u5934\u50CF\u4E0B\u65B9\u90FD\u62D6\u51FA\u4E00\u56E2\u7070\u5F71\uFF0C\u89C2\u611F\u810F\u3002 */
}
/* \u2463 \u4EBA\u540D 13.5px \u534A\u7C97 + \u9970\u6F14\u89D2\u8272\u6A2A\u6392\u8DDF\u968F\uFF0812px \u5F31\u5316\uFF09\u3002
   \u26A0 \u539F\u751F\u540D\u5B57/\u89D2\u8272 p \u90FD\u5E26 w-[120px] text-center\u2014\u2014\u4E0D\u6E05\u6389\u7684\u8BDD\u884C\u4E2D\u90E8\u51FA\u73B0\u5927\u7A7A\u9699\u3001
   \u6587\u5B57\u5728\u56FA\u5B9A\u5BBD\u76D2\u5B50\u91CC\u5C45\u4E2D\uFF0C\u89C6\u89C9\u4E0A\u300C\u504F\u79FB\u6563\u4E71\u300D\u3002 */
body.fnos-beautify ${COL} > :nth-child(3) a[href*="/v/person/"] p[class*="text-base"]{
  font-size:13.5px !important; font-weight:600 !important;
  margin:0 !important; flex-shrink:0 !important;
  width:auto !important; text-align:left !important;
}
body.fnos-beautify ${COL} > :nth-child(3) a[href*="/v/person/"] p:not([class*="text-base"]){
  font-size:12px !important; margin:0 0 0 10px !important;
  color:var(--fnos-muted,#86868b) !important;
  width:auto !important; text-align:left !important;
  flex:0 1 auto !important; min-width:0 !important;
  white-space:nowrap !important; overflow:hidden !important; text-overflow:ellipsis !important;
}
/* \u2463b [lc-1036] TMDB/\u672C\u5730\u8865\u5145\u4FE1\u606F\u69FD\uFF08\u53F3\u7F18\u5BF9\u9F50\uFF1BpersonWorks \u9010\u6F14\u5458\u5F02\u6B65\u6CE8\u5165\uFF09\uFF1A
   \u804C\u4E1A\u5206\u7C7B / \u751F\u65E5 / \u4EE3\u8868\u4F5C\uFF08\u53D6 TMDB \u4EBA\u7269\u8D44\u8BAF\u4E0E\u70ED\u95E8\u4F5C\u54C1\uFF09\u3002\u53EF\u6536\u7F29\uFF08min-width:0\uFF09\uFF0C
   \u884C\u5185\u62E5\u6324\u65F6\u5148\u4E8E\u540D\u5B57\u8BA9\u4F4D\u5E76\u7701\u7565\uFF0C\u4E0D\u4F1A\u9876\u5230\u5BB9\u5668\u53F3\u7F18\u5916\u3002 */
body.fnos-beautify ${COL} > :nth-child(3) a[href*="/v/person/"] .fn-cast-extra{
  margin-left:auto !important; flex:0 1 auto !important; min-width:0 !important;
  font-size:11px !important; color:var(--fnos-muted,#86868b) !important;
  white-space:nowrap !important; overflow:hidden !important; text-overflow:ellipsis !important;
  max-width:44% !important; text-align:right !important;
}

/* ===== F. hero \u6D77\u62A5\u5FAE\u6295\u5F71\uFF08hero \u6574\u4F53\u4FDD\u6301\u539F\u751F\uFF0C\u53EA\u8BA9\u6D77\u62A5\u66F4\u7ACB\u4F53\uFF09===== */
body.fnos-beautify ${HERO} img[class*="rounded"], body.fnos-beautify ${HERO} .shrink-0 img{
  box-shadow:0 16px 44px rgba(0,0,0,.34) !important;
}

/* ===== G. \u6CE8\u5165\u7684\u5168\u5C4F\u5E95\u56FE\u5C42\uFF08backdrop.ts \u521B\u5EFA\uFF09\uFF1A\u660E\u6697\u81EA\u9002\u5E94 scrim =====
   [lc-1017] __img \u4E3A A/B \u53CC\u5C42\u4EA4\u53C9\u6DE1\u6362\u7ED3\u6784\uFF0Copacity \u7531 backdrop.ts \u9010\u5C42 inline \u9A71\u52A8
   (\u6D3B\u8DC3\u5C42=var(--fnos-backdrop-img-opacity,.30)\uFF0C\u975E\u6D3B\u8DC3\u5C42=0)\uFF0C\u6837\u5F0F\u8868\u53EA\u7ED9\u8FC7\u6E21\u3002 */
.fnos-detail-backdrop{
  position:fixed !important; inset:0 !important; z-index:-1 !important;
  pointer-events:none !important; overflow:hidden !important;
  border-radius:16px !important; /* [lc-1025] \u56DB\u89D2\u968F\u7A97\u53E3\u5706\u89D2\uFF1Alight \u4E3B\u9898 __scrim \u9876\u90E8\u8FD1\u767D\uFF0C\u65B9\u5F62\u89D2\u4F1A\u9732\u767D\u8FB9 */
  transition:opacity .34s ease !important;
}
.fnos-detail-backdrop.is-leaving{ opacity:0 !important; }
.fnos-detail-backdrop__img{
  position:absolute !important; inset:-8% !important;
  background-size:cover !important; background-position:center 18% !important;
  filter:blur(52px) saturate(1.22) !important;
  transform:scale(1.12) !important;
  transition:opacity .5s ease !important;
}
.fnos-detail-backdrop__scrim{
  position:absolute !important; inset:0 !important;
  background:linear-gradient(to bottom,
    var(--fnos-scrim-top) 0%,
    var(--fnos-scrim-mid) 42%,
    var(--fnos-scrim-bot) 100%) !important;
}

/* ===== H. \u77AC\u95F4\u52A0\u8F7D\u5C42\uFF08backdrop.ts \u521B\u5EFA\uFF09\uFF1A\u7F13\u5B58\u6D77\u62A5 + \u9AA8\u67B6 shimmer\uFF0C\u76D6\u4F4F fnOS \u539F\u751F\u767D\u5C4F ===== */
.fnos-instant-layer{
  position:fixed !important; inset:0 !important; z-index:2147483000 !important;
  display:flex !important; align-items:center !important; justify-content:center !important;
  background:var(--semi-color-bg-0,#0b0b0f) !important;
  border-radius:16px !important; /* [lc-1025] \u8FDB\u8BE6\u60C5\u77AC\u95F4\u7684\u5168\u7A97\u5B9E\u5FC3\u5C42\uFF0C\u56DB\u89D2\u968F\u7A97\u53E3\u5706\u89D2 */
  transition:opacity .32s ease !important; overflow:hidden !important;
}
.fnos-instant-layer.is-hiding{ opacity:0 !important; pointer-events:none !important; }
.fnos-instant-layer__bg{
  position:absolute !important; inset:-6% !important;
  background-size:cover !important; background-position:center 22% !important;
  filter:blur(40px) saturate(1.2) !important; transform:scale(1.1) !important; opacity:.5 !important;
}
.fnos-instant-layer__scrim{ position:absolute !important; inset:0 !important; background:linear-gradient(to bottom,rgba(0,0,0,.2),rgba(0,0,0,.6)) !important; }
.fnos-instant-layer__body{ position:relative !important; z-index:2 !important; display:flex !important; gap:22px !important; align-items:flex-start !important; padding:0 46px !important; width:100% !important; max-width:1180px !important; box-sizing:border-box !important; }
.fnos-instant-layer__poster{ width:214px !important; height:320px !important; flex:0 0 214px !important; border-radius:14px !important; object-fit:cover !important; box-shadow:0 14px 40px rgba(0,0,0,.5) !important; background:rgba(255,255,255,.06) !important; }
.fnos-instant-layer__lines{ flex:1 1 auto !important; min-width:0 !important; display:flex !important; flex-direction:column !important; gap:14px !important; padding-top:116px !important; }
.fnos-instant-skel{ border-radius:8px !important; background:linear-gradient(90deg,rgba(255,255,255,.07) 25%,rgba(255,255,255,.16) 37%,rgba(255,255,255,.07) 63%) !important; background-size:400% 100% !important; animation:fnos-instant-shimmer 1.3s ease infinite !important; }
@keyframes fnos-instant-shimmer{ 0%{background-position:100% 50%} 100%{background-position:0 50%} }

/* ===== I. \u5EF6\u540E\u6CE8\u5165\u7684 TMDB \u5267\u96C6\u4FE1\u606F\u5361\uFF08tmdbCard.ts\uFF0C\u8FFD\u52A0\u8FDB\u53F3\u5217\uFF09=====
   \u6392\u7248\u8303\u5F0F(lc-985 \u7ACB\u3001lc-988 \u6269)\uFF1A\u5BF9\u6807 Netflix / Apple TV+ / TMDB \u4FA7\u680F\uFF0C\u5F03\u7528\u540E\u53F0\u8868\u5355\u5F0F label-value \u53CC\u5217\u3002
   \u5206\u6BB5(lc-988 \u7ACB\u3001lc-1006 \u53BB\u7B80\u4ECB)\uFF1A\u8BC4\u5206\u5757(\u89C6\u89C9\u951A) \u2192 \u6807\u8BED \u2192 meta \u4E32(\u65E0 label) \u2192 \u4E8B\u5B9E\u533A(\u7A84 label)
     \u2192 \u4E3B\u521B \u2192 \u672C\u5B63 \u2192 \u5267\u7167 \u2192 \u76F8\u4F3C\u5267\u96C6 \u2192 \u66F4\u591A(\u522B\u540D/\u5173\u952E\u8BCD/\u5728\u7EBF\u770B/\u70ED\u5EA6/\u7F16\u53F7) \u2192 \u5916\u94FE \u2192 \u6765\u6E90\u884C\u3002
   \u4E3A\u4EC0\u4E48\u8FD9\u4E48\u957F\uFF1A\u98DE\u725B\u539F\u751F\u5B63\u9875**\u5B8C\u5168\u6CA1\u6709**\u8FD9\u4E9B\u6570\u636E\uFF0C\u5168\u662F\u672C\u63D2\u4EF6\u4ECE TMDB \u8865\u7684\uFF1B
     \u7528\u6237\u660E\u786E\u8981\u6C42\u300C\u5C3D\u53EF\u80FD\u591A\u83B7\u53D6\u548C\u663E\u793A\u300D\u3002\u2234 \u5185\u5BB9\u4EE5\u300C\u539F\u751F\u6CA1\u6709\u7684\u300D\u4E3A\u754C\uFF0C\u4E0D\u505A\u5220\u51CF\u3002
     \u26A0 \u5267\u96C6\u7B80\u4ECB(lc-1006 \u6309\u7528\u6237\u8981\u6C42\u79FB\u9664)\uFF1A\u5361\u5185**\u4E0D\u518D\u6E32\u67D3** show overview(\u539F\u2463)\u4E0E season overview
       (\u539F\u2466\u5185)\u3002\u7528\u6237\u5B9E\u6D4B\u5F53\u524D\u5267 hero \u9876\u90E8\u5DF2\u6709\u539F\u751F\u7B80\u4ECB\uFF0C\u5361\u5185\u4E24\u6BB5\u5C5E\u91CD\u590D\u3002**\u4EE3\u4EF7(\u5DF2\u77E5\u53D6\u820D)**\uFF1A
       \u539F\u751F hero \u7B80\u4ECB\u4E3A\u7A7A\u7684\u5267\u5C06\u5361\u5185\u4E5F\u65E0\u7B80\u4ECB \u2014\u2014 lc-988 \u5B9E\u6D4B\u76D7\u5893\u738B hero innerText \u4EC5
       \u300C\u76D7\u5893\u738B \u7B2C 1 \u5B63 \u7B2C 1 \u96C6 2026\u300D\u3001\u6D4B\u8BD5/Betas \u5B63 getEditDetail overview="" \u5373\u5C5E\u6B64\u7C7B\u3002
       \u7528\u6237\u5DF2\u786E\u8BA4\u63A5\u53D7\u6B64\u53D6\u820D\uFF0C\u52FF\u518D"\u628A\u7B80\u4ECB\u8865\u56DE\u5361\u5185"\u3002
   \u53BB\u91CD(\u4ECD\u7136\u6210\u7ACB)\uFF1A\u6807\u9898\u4E0D\u6E32\u67D3(hero \u5DF2\u6709)\uFF1B\u4E3B\u6F14 cast \u4E0D\u6E32\u67D3(\u539F\u751F\u300C\u6F14\u804C\u4EBA\u5458\u300D\u533A\u5B9E\u673A\u786E\u8BA4\u6709\u5934\u50CF+\u59D3\u540D\u6A2A\u6ED1)\uFF0C
     \u4F46\u4E3B\u521B\u5206\u5DE5(\u521B\u4F5C\u8005/\u5BFC\u6F14/\u7F16\u5267/\u4F5C\u66F2/\u5236\u7247/\u5236\u4F5C)\u539F\u751F\u533A\u6CA1\u6709 \u2192 \u8865\uFF1B
     \u539F\u540D\u964D\u5230\u4E8B\u5B9E\u533A\u672B\u884C(\u65E5\u6587/\u97E9\u6587\u539F\u540D\u5E38\u5360\u4E24\u4E09\u884C\uFF0C\u653E\u9876\u90E8\u4F1A\u51B2\u6563\u8BC4\u5206\u5757\u4E0E meta \u4E32\u7684\u8282\u594F)\u3002
   \u5206\u7EC4\u53EA\u9760\u7559\u767D + \u53D1\u4E1D\u7EBF(__sec \u7684 border-top) + 11px \u5C0F\u6807\u9898\uFF0C**\u8282\u5185\u96F6\u5BB9\u5668**(\u7528\u6237\u660E\u786E\u8981\u6C42
     \u300C\u53EA\u8981\u4E00\u4E2A\u5927\u7684\u5BB9\u5668\u5305\u8D77\u6765\uFF0C\u5185\u90E8\u7684\u5404\u5C0F\u6807\u9898\u6587\u5B57\u90FD\u4E0D\u8981\u6709\u5BB9\u5668\u5305\u88F9\u300D)\u3002

   \u26A0 \u547D\u540D\u786C\u7EA6\u675F(lc-987, \u7528\u6237\u660E\u786E\u8981\u6C42\u300C\u53EA\u8981\u4E00\u4E2A\u5927\u7684\u5BB9\u5668\u5305\u8D77\u6765\uFF0C\u5185\u90E8\u7684\u5404\u5C0F\u6807\u9898\u6587\u5B57\u90FD\u4E0D\u8981\u6709\u5BB9\u5668\u5305\u88F9\u300D)\uFF1A
     glassUI.ts \u7684\u7EC4\u4EF6\u7EA7\u73BB\u7483\u89C4\u5219\u5199\u4F5C [class*="card"] \u2014\u2014 \u90A3\u662F**\u5B50\u4E32**\u5339\u914D\u3002\u5185\u90E8\u5757\u539F\u5148\u53EB
     fnos-beautify-card__*\uFF0C\u5168\u90FD\u542B card \u5B50\u4E32 \u2192 \u8BC4\u5206\u5757/meta/\u4E8B\u5B9E\u533A/\u5916\u94FE/\u6765\u6E90\u884C\u4E43\u81F3\u6BCF\u4E00\u4E2A __row
     \u90FD\u88AB\u5404\u81EA\u5957\u4E0A background + backdrop-filter:blur(14px) + border + box-shadow\uFF0C\u4E00\u5C42\u5C42\u5C0F\u73BB\u7483\u6846
     \u53E0\u5728\u5927\u6846\u91CC(\u8FD8\u987A\u5E26\u8FDD\u80CC\u672C\u6587\u4EF6\u5F53\u65F6\u300C\u5168\u8868\u96F6 backdrop-filter\u300D\u7684\u4F4E GPU \u7EA6\u675F\uFF1B
     \u8BE5\u7EA6\u675F\u5DF2\u4E8E lc-990 \u4E3A\u9876\u680F\u73BB\u7483\u6761\u7834\u4F8B**\u4E00\u5904**\uFF0C\u89C1 L \u6BB5\u4E0E\u6587\u4EF6\u5934\u7B2C 7 \u6761)\u3002
     \u4FEE\u6CD5\u9009\u300C\u6539\u540D\u8BA9\u9009\u62E9\u5668\u6839\u672C\u4E0D\u5339\u914D\u300D\u800C\u4E0D\u662F\u5199\u66F4\u9AD8\u7279\u5F02\u6027 !important \u53BB\u5BF9\u6297 \u2014\u2014
     \u4F9D\u636E\u662F glassUI.ts \u81EA\u5DF1\u7684\u6559\u8BAD\u6CE8\u91CA\u300C\u4E8B\u540E\u6392\u9664\u89C4\u5219 !important \u5BF9\u6297\u4E0D\u7A33\u5B9A\u300D\u3002
     \u2234 \u5185\u90E8\u4E00\u5F8B\u7528 fnos-showinfo__ \u524D\u7F00(\u4E0D\u542B glassUI \u4EFB\u4F55\u5B50\u4E32 token)\uFF1B
       \u5916\u5C42**\u523B\u610F\u4FDD\u7559** fnos-beautify-card \u8FD9\u4E2A\u540D\u5B57\uFF0C\u8BA9\u5B83\u6210\u4E3A\u5168\u7AD9\u73BB\u7483\u89C4\u5219\u552F\u4E00\u547D\u4E2D\u7684\u5143\u7D20 = \u90A3\u4E2A\u5927\u5BB9\u5668\u3002
     \u5F80\u5185\u90E8\u5757\u52A0\u65B0 class \u65F6\uFF0C\u5FC5\u987B\u5148\u786E\u8BA4\u540D\u5B57\u91CC\u4E0D\u542B card/Card/panel/Panel/search/Search/navbar/topbar/
     appbar/toolbar/playbar/control-bar/z-10/z-20/header-bar/nav-bar/page-header/list-head \u4EFB\u4E00\u5B50\u4E32\u3002 */
/* \u5927\u5BB9\u5668\u672C\u4F53\u3002\u73BB\u7483\u6A21\u5F0F\u5F00\uFF1AglassUI \u7684\u89C4\u5219\u7279\u5F02\u6027\u66F4\u9AD8\uFF0C\u4F1A\u628A\u4E0B\u9762\u7684 background/border/box-shadow
   \u6362\u6210\u78E8\u7802\u9762\u677F(\u5B83\u4ECE\u4E0D\u8BBE border-radius/padding\uFF0C\u6545\u5706\u89D2\u4E0E\u5185\u8FB9\u8DDD\u59CB\u7EC8\u7531\u672C\u89C4\u5219\u51B3\u5B9A)\u3002
   \u73BB\u7483\u6A21\u5F0F\u5173\uFF1AglassUI \u6574\u7EC4\u89C4\u5219\u8981\u6C42 html[data-fntv-glass]\uFF0C\u4E0D\u5339\u914D \u2192 \u53EA\u6709\u672C\u89C4\u5219\u751F\u6548\uFF0C
   \u9760\u534A\u900F\u660E\u586B\u5145 + \u53D1\u4E1D\u8FB9\u6846\u7ED9\u51FA\u540C\u7B49\u7684\u300C\u6D6E\u8D77\u9762\u677F\u300D\u89C2\u611F\uFF0C\u4E24\u79CD\u6A21\u5F0F\u4E0B\u90FD\u6070\u597D\u4E00\u4E2A\u5927\u5BB9\u5668\u3002
   \u524D\u63D0\uFF1AA \u6BB5\u7684\u53F3\u5217\u6E05\u6846\u89C4\u5219\u5DF2\u7528 :not(.fnos-beautify-card) \u8C41\u514D\u672C\u5361\uFF0C\u5426\u5219\u5B83 (0,5,1) \u4F1A\u538B\u6389\u8FD9\u91CC (0,1,0)\u3002 */
.fnos-beautify-card{
  background:var(--fnos-panel-fill) !important;
  border:1px solid var(--fnos-hairline-soft) !important;
  box-shadow:none !important;
  border-radius:14px !important;
  padding:16px 18px !important; margin:0 0 10px !important;
  box-sizing:border-box !important;
  color:var(--semi-color-text-0,#1d1d1f) !important;
  font-family:-apple-system,BlinkMacSystemFont,"SF Pro Text","PingFang SC","HarmonyOS Sans SC","Microsoft YaHei","Segoe UI",system-ui,sans-serif !important;
  font-size:13px !important; line-height:1.6 !important;
  -webkit-font-smoothing:antialiased !important;
}
/* \u7EC4\u95F4\u8DDD\u7531\u300C\u76F8\u90BB\u5757\u300D\u4E00\u6761\u89C4\u5219\u7EDF\u4E00\u627F\u62C5\uFF1A\u4EFB\u4F55\u4E00\u6BB5\u56E0\u6570\u636E\u7F3A\u5931\u800C\u4E0D\u6E32\u67D3\u65F6\uFF0C\u95F4\u8DDD\u90FD\u4E0D\u4F1A\u584C\u9677\u3002 */
.fnos-showinfo__block + .fnos-showinfo__block{ margin-top:18px !important; }
/* \u2460 \u8BC4\u5206\u5757\uFF1A34px \u5927\u6570\u5B57\u662F\u53F3\u680F\u552F\u4E00\u7684\u89C6\u89C9\u951A\uFF08\u65E7\u7248 17px \u4E0E 13px \u6B63\u6587\u884C\u51E0\u4E4E\u65E0\u5C42\u7EA7\u5DEE \u2192 \u8BC4\u5206\u88AB\u57CB\u6CA1\uFF09\u3002 */
.fnos-showinfo__rating{ display:flex !important; align-items:baseline !important; }
.fnos-showinfo__num{
  font-size:34px !important; font-weight:700 !important; line-height:1 !important;
  letter-spacing:-.03em !important; font-variant-numeric:tabular-nums !important;
  color:var(--semi-color-text-0,#1d1d1f) !important;
}
.fnos-showinfo__outof{ margin-left:4px !important; font-size:12px !important; font-weight:500 !important; color:var(--fnos-muted) !important; }
.fnos-showinfo__rsub{ display:flex !important; align-items:center !important; gap:9px !important; margin-top:7px !important; }
/* \u534A\u661F\uFF1A\u5E95\u5C42\u7070\u661F + \u9876\u5C42\u91D1\u661F\u6309 inline width \u88C1\u5207\u3002\u7EAF CSS\uFF0C\u65E0 SVG\u3001\u65E0\u73AF\u5F62\u8FDB\u5EA6(\u90A3\u4F1A\u5F15\u5165\u65B0\u7684\u300C\u6846\u300D)\u3002 */
.fnos-showinfo__stars{ position:relative !important; display:inline-block !important; font-size:12px !important; line-height:1 !important; letter-spacing:1.5px !important; }
.fnos-showinfo__stars-bg{ color:var(--fnos-hairline) !important; }
.fnos-showinfo__stars-fg{ position:absolute !important; left:0 !important; top:0 !important; overflow:hidden !important; white-space:nowrap !important; color:#ff9f0a !important; }
.fnos-showinfo__votes{ font-size:11.5px !important; color:var(--fnos-muted) !important; }
/* \u2461 meta \u4E32\uFF1A\u65E0 label \u7684\u4E24\u884C\u7070\u5B57\uFF0C\u53D6\u4EE3\u65E7\u7248\u300C\u72B6\u6001/\u89C4\u6A21/\u7C7B\u578B/\u5355\u96C6\u300D\u56DB\u884C label-value\u3002 */
.fnos-showinfo__meta{ font-size:12.5px !important; line-height:1.7 !important; color:var(--semi-color-text-1,#3c3c43) !important; }
.fnos-showinfo__meta-sub{ font-size:12px !important; color:var(--fnos-muted) !important; }
/* \u2462 \u4E8B\u5B9E\u533A\uFF1Alabel \u5217 3.4em(\u65E7\u7248 62px \u592A\u5BBD\uFF0C\u628A value \u63A8\u5F97\u8FC7\u8FDC\uFF0C\u56DB\u4E2A\u4E2D\u6587\u5B57\u5BBD\u521A\u597D)\u4FDD\u8BC1 value \u5DE6\u7F18\u5BF9\u9F50\uFF1B
     \u7EC4\u5185\u9760 4px padding \u5206\u884C\uFF0C\u65E0\u6A2A\u7EBF\u3002 */
.fnos-showinfo__row{ display:flex !important; gap:12px !important; align-items:baseline !important; padding:4px 0 !important; }
.fnos-showinfo__k{ flex:0 0 3.4em !important; font-size:12px !important; color:var(--fnos-muted) !important; }
.fnos-showinfo__v{
  flex:1 1 auto !important; min-width:0 !important; font-size:12.5px !important; line-height:1.6 !important;
  color:var(--semi-color-text-0,#1d1d1f) !important; word-break:break-word !important;
}
/* \u2462b \u5206\u8282(lc-988 \u6269\u5B57\u6BB5\u540E\u65B0\u589E)\uFF1A\u4E00\u6761\u53D1\u4E1D\u7EBF + 11px \u5C0F\u6807\u9898\uFF0C\u8282\u5185**\u96F6\u5BB9\u5668**(\u7528\u6237\u660E\u786E\u8981\u6C42
     \u300C\u53EA\u8981\u4E00\u4E2A\u5927\u7684\u5BB9\u5668\u5305\u8D77\u6765\uFF0C\u5185\u90E8\u7684\u5404\u5C0F\u6807\u9898\u6587\u5B57\u90FD\u4E0D\u8981\u6709\u5BB9\u5668\u5305\u88F9\u300D)\u3002
     \u8282\u95F4\u8DDD\u6CBF\u7528\u65E2\u6709 __block \u76F8\u90BB\u89C4\u5219(18px)\uFF0C__sec \u81EA\u8EAB\u53EA\u8865 padding-top \u8BA9\u7EBF\u4E0D\u8D34\u5B57\u3002
     \u26A0 \u7C7B\u540D\u4E25\u7981\u542B glassUI \u5B50\u4E32 token(card/panel/search/navbar/z-10/z-20/list-head\u2026)\uFF1A
       sec / sec-t / tag / ov / stills / still / recs \u5747\u5DF2\u9010\u4E2A\u6838\u5BF9\u8FC7\u6E05\u5355\uFF0C\u5B89\u5168\u3002 */
.fnos-showinfo__sec{ padding-top:14px !important; border-top:1px solid var(--fnos-hairline-soft) !important; }
.fnos-showinfo__sec-t{
  font-size:11px !important; letter-spacing:.06em !important; line-height:1 !important;
  color:var(--fnos-muted) !important; margin-bottom:8px !important;
}
/* \u6807\u8BED\uFF1A\u6BD4\u6B63\u6587\u66F4\u65E9\u7ED9\u51FA\u8C03\u6027\uFF0C\u5F31\u5316\u5230\u7070\u5B57\u4E00\u7EA7\u3002 */
.fnos-showinfo__tag{ font-size:12.5px !important; line-height:1.6 !important; color:var(--fnos-muted) !important; }
/* \u5267\u7167\uFF1A3 \u5F20\u7B49\u5BBD 16:9\u3002img \u521D\u59CB opacity 0 + \u65E0 src(\u6E32\u67D3\u9636\u6BB5\u96F6\u8BF7\u6C42)\uFF0C
   \u53D6\u5230 dataUrl \u540E\u7531 _fillStills \u52A0 is-ready \u6DE1\u5165\uFF1B\u53D6\u4E0D\u5230\u7684\u5355\u5F20\u4F1A\u88AB\u6458\u6389\uFF0C\u4E0D\u7559\u7A7A\u4F4D\u3002
   aspect-ratio \u800C\u975E height\uFF1A\u5BBD\u5EA6\u662F calc \u51FA\u6765\u7684\u767E\u5206\u6BD4\uFF0C\u5199\u6B7B height \u5728\u7A84\u680F\u4F1A\u53D8\u5F62\u3002 */
.fnos-showinfo__stills{ display:flex !important; gap:8px !important; }
.fnos-showinfo__still{
  width:calc((100% - 16px) / 3) !important; aspect-ratio:16 / 9 !important; object-fit:cover !important;
  border-radius:8px !important; background:var(--fnos-hairline-soft) !important;
  opacity:0 !important; transition:opacity .3s ease !important;
}
.fnos-showinfo__still.is-ready{ opacity:1 !important; }
/* \u76F8\u4F3C\u5267\u96C6\uFF1A\u7EAF\u6587\u672C\u94FE\u63A5\u6D41(\xB7 \u5206\u9694)\uFF0C\u4E0D\u662F\u6D77\u62A5\u5899 \u2014\u2014 \u6D77\u62A5\u5899\u4F1A\u5F15\u5165\u4E00\u6392\u65B0\u6846\u3002 */
.fnos-showinfo__recs{ font-size:12.5px !important; line-height:1.8 !important; }
.fnos-showinfo__recs a{ color:var(--semi-color-text-0,#1d1d1f) !important; text-decoration:none !important; }
.fnos-showinfo__recs a:hover{ color:var(--fnos-accent) !important; text-decoration:underline !important; }
.fnos-showinfo__recs i{ font-style:normal !important; color:var(--semi-color-text-3,#c7c7cc) !important; margin:0 6px !important; }
/* \u2463 \u5916\u94FE\uFF1A\u7EC4\u95F4\u8DDD\u7EDF\u4E00\u7531 __block \u76F8\u90BB\u89C4\u5219\u7ED9\uFF0C\u8FD9\u91CC\u4E0D\u518D\u81EA\u5E26 margin-top\u3002 */
.fnos-showinfo__links{ display:flex !important; flex-wrap:wrap !important; gap:4px 12px !important; align-items:center !important; font-size:12.5px !important; }
.fnos-showinfo__links a{ color:var(--fnos-accent) !important; text-decoration:none !important; font-weight:500 !important; }
.fnos-showinfo__links a:hover{ text-decoration:underline !important; }
.fnos-showinfo__links span{ color:var(--semi-color-text-3,#c7c7cc) !important; }
.fnos-showinfo__loading,.fnos-showinfo__error{ color:var(--fnos-muted) !important; font-size:12.5px !important; padding:8px 0 !important; }
/* [lc-1039] \u5B63\u9875\u5361\u9AA8\u67B6\u5360\u4F4D\uFF08tmdbCard.ts seasonSkeletonHtml\uFF09\uFF1A\u6570\u636E\u672A\u5230\u65F6\u6309\u6700\u7EC8\u7248\u5F0F\u94FA\u7070\u5757\u2014\u2014
   \u5267\u7167 3 \u683C(\u540C .fnos-showinfo__still \u7684\u4E09\u7B49\u5206 16:9) + \u5206\u8282(\u53D1\u4E1D\u7EBF+\u5C0F\u6807\u9898+3 \u884C) + \u5916\u94FE\u884C\u3002
   \u534A\u900F\u660E fill \u968F\u660E\u6697\u4E3B\u9898\uFF1B\u8109\u51B2\u53EA\u52A8 opacity(\u5408\u6210\u5668\u8DEF\u5F84\uFF0C\u96F6\u5E03\u5C40\u6296\u52A8)\uFF0C\u9519\u5CF0 delay \u51FA\u547C\u5438\u611F\uFF1B
   \u78C1\u76D8\u7F13\u5B58\u547D\u4E2D\u65F6\u9AA8\u67B6\u6BEB\u79D2\u7EA7\u5373\u88AB\u771F\u5B9E\u5185\u5BB9\u6574\u5757\u66FF\u6362\u3002 */
.fnos-showinfo__skel i{
  display:block !important;
  background:var(--semi-color-fill-0,rgba(128,128,128,.16)) !important;
  border-radius:6px !important;
  animation:fnos-skel-pulse 1.5s ease-in-out infinite !important;
}
.fnos-showinfo__skel-stills{ display:flex !important; gap:8px !important; }
.fnos-showinfo__skel-stills i{
  width:calc((100% - 16px) / 3) !important; aspect-ratio:16 / 9 !important;
  border-radius:8px !important;
}
.fnos-showinfo__skel-stills i:nth-child(2){ animation-delay:.22s !important; }
.fnos-showinfo__skel-stills i:nth-child(3){ animation-delay:.44s !important; }
.fnos-showinfo__skel-sec{
  margin-top:18px !important; padding-top:14px !important;
  border-top:1px solid var(--fnos-hairline-soft) !important;
}
.fnos-showinfo__skel-t{ width:52px !important; height:11px !important; margin-bottom:2px !important; animation-delay:.1s !important; }
.fnos-showinfo__skel-l{ height:12px !important; margin-top:9px !important; }
.fnos-showinfo__skel-l:nth-of-type(3){ animation-delay:.18s !important; }
.fnos-showinfo__skel-l:nth-of-type(4){ animation-delay:.36s !important; }
.fnos-showinfo__skel-links{ display:flex !important; gap:12px !important; margin-top:18px !important; }
.fnos-showinfo__skel-links i{ width:40px !important; height:12px !important; }
.fnos-showinfo__skel-links i:nth-child(2){ animation-delay:.15s !important; }
.fnos-showinfo__skel-links i:nth-child(3){ animation-delay:.3s !important; }
.fnos-showinfo__skel-links i:nth-child(4){ animation-delay:.45s !important; }
@keyframes fnos-skel-pulse{ 0%,100%{ opacity:.45; } 50%{ opacity:1; } }
@media (prefers-reduced-motion:reduce){
  .fnos-showinfo__skel i{ animation:none !important; opacity:.5 !important; }
}
/* \u2464 \u6765\u6E90\u884C\uFF1A\u5168\u5361\u6700\u5F31\u4E00\u7EA7(10.5px)\u3002\u5237\u65B0\u9ED8\u8BA4\u7070\u3001hover \u624D\u67D3 accent \u2014\u2014
     \u5B83\u662F\u5F00\u53D1\u8005\u89C6\u89D2\u7684\u64CD\u4F5C\uFF0C\u4E0D\u8BE5\u548C TMDB/IMDb \u5916\u94FE\u62A2\u540C\u4E00\u7EA7\u89C6\u89C9\u6743\u91CD\u3002 */
.fnos-showinfo__foot{
  margin-top:16px !important;
  display:flex !important; justify-content:space-between !important; align-items:center !important; gap:10px !important;
  font-size:10.5px !important; color:var(--fnos-muted) !important;
}
.fnos-showinfo__refresh{
  background:transparent !important; border:none !important; padding:0 2px !important; cursor:pointer !important;
  color:var(--fnos-muted) !important; font-size:12px !important; line-height:1 !important; font-family:inherit !important;
  transition:color .18s ease !important;
}
.fnos-showinfo__refresh:hover{ color:var(--fnos-accent) !important; }

/* ===== J. \u6E05\u6670\u5EA6\u6807\u8BC6\uFF1A\u539F\u751F\u89D2\u6807(\u8D34\u7F29\u7565\u56FE\u53F3\u4E0B) \u2192 \u96C6\u6807\u9898\u540E\u7684\u5C0F\u56FE\uFF08epResolution.ts \u6CE8\u5165\uFF09=====
   \u26A0 \u5B9E\u8BC1\u7EA0\u6B63(lc-986, \u7528\u6237\u63D0\u4F9B\u7684\u771F\u5B9E DOM): \u539F\u751F\u6E05\u6670\u5EA6\u6807\u8BC6**\u4E0D\u662F\u6587\u672C**\uFF0C\u662F\u4E00\u5F20 base64 \u4F4D\u56FE\u2014\u2014
     \u7F29\u7565\u56FE\u5BB9\u5668 > div.absolute.bottom-0(\u5E95\u90E8\u6E10\u53D8\u5C42) > div.absolute.bottom-2.5.right-2.5.flex.gap-1.5
       > div.flex.h-[22px].items-center > img[src^="data:image/png;base64"][alt=""]
     \u6240\u4EE5 lc-984 \u7684\u300C\u6587\u672C\u53F6\u5B50 + \u6E05\u6670\u5EA6\u8BCD\u8868\u300D\u6C38\u8FDC\u5931\u914D\uFF0C\u90A3\u7248\u80F6\u56CA\u4E00\u6B21\u90FD\u6CA1\u6CE8\u5165\u6210\u529F\u3002
   \u73B0\u5728\u6539\u4E3A\u514B\u9686\u8FD9\u5F20\u4F4D\u56FE\uFF1A\u56FE\u91CC\u753B\u7684\u662F\u4EC0\u4E48(1080/4K/HDR\u2026)\u8BFB\u4E0D\u6210\u6587\u5B57\uFF0C\u514B\u9686\u662F\u552F\u4E00\u4FDD\u771F\u505A\u6CD5\u3002
   \u9690\u85CF\u8D70 class \u800C\u975E\u5220\u8282\u70B9: \u539F\u751F\u89D2\u6807\u53EA\u88AB\u52A0\u6807\u8BB0, DOM \u4F4D\u7F6E/\u5C5E\u6027/src \u5168\u4E0D\u52A8, teardown \u6458\u6389\u5373\u590D\u539F\u3002 */
body.fnos-beautify .fnos-res-native-hidden{ display:none !important; }
/* \u6807\u9898\u540E\u7684\u6807\u8BC6\uFF1A\u88F8\u56FE\uFF0C\u4E0D\u5957\u6846\u4E0D\u52A0\u5E95\u8272\u3002\u4F4D\u56FE\u672C\u8EAB\u5DF2\u662F\u4E0D\u900F\u660E\u8272\u5757(palette PNG \u65E0 alpha)\uFF0C
   \u518D\u5305\u4E00\u5C42 pill \u5C31\u6210\u4E86\u300C\u6846\u91CC\u5957\u6846\u300D\u3002 */
body.fnos-beautify .fnos-ep-res{
  display:inline-block !important; margin-left:7px !important;
  vertical-align:middle !important; line-height:0 !important; white-space:nowrap !important;
}
body.fnos-beautify .fnos-ep-res-img{
  display:block !important; height:15px !important; width:auto !important;  /* \u4FDD\u6301\u4F4D\u56FE\u56FA\u6709\u6BD4\u4F8B */
  border-radius:3px !important;
}
/* \u80F6\u56CA append \u5728\u6807\u9898 p \u672B\u5C3E: \u82E5\u8BE5 p \u5E26 truncate(nowrap+ellipsis) \u6216 line-clamp, \u957F\u96C6\u6807\u9898\u4F1A\u628A\u80F6\u56CA\u88C1\u6CA1\u3002
   \u7528 :has \u7CBE\u51C6\u53EA\u89E3\u7981\u300C\u771F\u6536\u5230\u4E86\u80F6\u56CA\u7684\u90A3\u4E2A p\u300D, \u4E0D\u5F71\u54CD\u5176\u5B83\u6BB5\u843D\u3002 */
body.fnos-beautify ${COL} > :nth-child(2) [data-id="details"] p:has(> .fnos-ep-res){
  display:block !important; white-space:normal !important;
  overflow:visible !important; text-overflow:clip !important;
  -webkit-line-clamp:unset !important;
}

/* ===== K. \u9876\u680F\u5DE6\u4E0A\u89D2\u56FE\u6807\u6309\u94AE\u914D\u8272\u8865\u9F50\uFF08home / hamburger\uFF1Blc-989\uFF09=====
   \u26A0 \u8FD9\u662F**\u98DE\u725B\u539F\u751F\u81EA\u5DF1\u7684 bug**\uFF0C\u6211\u4EEC\u53EA\u662F\u8865\u9F50\u5B83\u5DF2\u7ECF\u7528\u5728\u300C\u8FD4\u56DE\u300D\u6309\u94AE\u4E0A\u7684\u540C\u7B49\u8BED\u4E49\u3002
   \u5B9E\u6D4B\uFF08\u6D3B\u4F53 NAS /v/tv/season/<id>\uFF0C\u6D45\u8272\u4E3B\u9898 = \u7528\u6237\u9ED8\u8BA4\uFF0CelementsFromPoint \u4E8E\u6309\u94AE\u4E2D\u5FC3 (74,41)\uFF09:
     \u8BE6\u60C5\u9875\u9876\u680F\u80CC\u666F\u7531\u4E09\u5C42\u53E0\u6210\u3001\u4E14**\u6052\u6697**\uFF08\u4E0E\u4E3B\u9898\u65E0\u5173\uFF09:
       \u2460 div.z-[2].h-[80px].top-0.w-full  \u2192 linear-gradient(rgba(0,0,0,.5) \u2192 rgba(0,0,0,0))
       \u2461 div.gradient-for-full            \u2192 linear-gradient(90deg, rgba(25,25,26,.96) 0%, .74 28%, \u2026)
       \u2462 div.semi-always-dark.h-[470px]   \u2192 background-color: rgb(25,25,26)
     \u98DE\u725B\u53EA\u7ED9\u300C\u8FD4\u56DE\u300D\u6309\u94AE\u5355\u72EC\u5305\u4E86 .semi-always-dark \u2192 \u6052\u767D rgb(255,255,255)\uFF0C\u5BF9\u6BD4\u5EA6 19.2:1\uFF0C\u6B63\u786E\u3002
     \u5374**\u6F0F\u4E86\u5B83\u5DE6\u8FB9\u7684 home \u4E0E hamburger**: \u4E24\u8005\u8D70 text-[var(--semi-color-text-1)]\uFF0C\u6D45\u8272\u4E3B\u9898\u4E0B
     computed color = rgba(0,0,0,.8)\uFF08home \u7684 svg fill \u5B9E\u6D4B rgb(0,0,0)\uFF09\u2192 \u6DF1\u56FE\u6807\u538B\u5728\u6052\u6697\u80CC\u666F\u4E0A\u3002
   \u91CF\u5316: \u80CC\u666F\u5408\u6210 rgb(18.9)\uFF08\u2460 \u5728 y=41 \u5904 alpha 0.244\uFF09\u2192 \u4FEE\u6B63\u524D\u5BF9\u6BD4\u5EA6 **1.10:1**
     \uFF08WCAG \u975E\u6587\u672C\u6700\u4F4E\u95E8\u69DB 3:1\uFF0C\u7B49\u4E8E\u770B\u4E0D\u89C1\uFF09\uFF1B\u4FEE\u6B63\u540E **12.03:1**\u3002
     /v/tv/<id>\uFF08\u975E season\uFF09\u8BE6\u60C5\u9875\u80CC\u666F\u4E3A\u7EAF rgb(25,25,26) \u2192 before 1.16:1 / after 11.53:1\uFF0C\u540C\u4E00\u7ED3\u8BBA\u3002
     \u65C1\u8BC1: \u53F3\u4E0A\u89D2\u641C\u7D22/\u7528\u6237/\u8BBE\u7F6E\u4E09\u4E2A .semi-button-content \u5728\u6D45\u8272\u4E3B\u9898\u4E0B\u5B9E\u6D4B\u4E5F\u5DF2\u662F rgba(255,255,255,.8)
     \u2014\u2014\u98DE\u725B\u540C\u6837\u6309\u6052\u6697\u5904\u7406\uFF0C\u53EA\u6709 home/hamburger \u662F\u6F0F\u7F51\u7684\u4E24\u4E2A\u3002
   \u53D6\u503C: --fnos-topbar-fg = rgba(255,255,255,.8)\uFF0C\u6B63\u662F\u6697\u8272\u4E3B\u9898\u4E0B --semi-color-text-1 \u7684\u539F\u751F\u503C\u3002
     \u4E0D\u53D1\u660E\u65B0\u7684\u989C\u8272\u5173\u7CFB\uFF0C\u53EA\u662F\u8BA9\u6D45\u8272\u4E3B\u9898\u4E0E\u6697\u8272\u4E3B\u9898\u89C2\u611F\u4E00\u81F4\uFF08\u6700\u5C0F\u5E72\u9884\uFF09\u3002
   \u26A0 \u5FC5\u987B\u5E26 svg \u540E\u4EE3\u9009\u62E9\u5668: home \u7684 svg \u81EA\u8EAB class \u4E5F\u542B text-[var(--semi-color-text-1)]
     \uFF08h-[22px] cursor-pointer align-top leading-sm text-[var(--semi-color-text-1)]\uFF09\uFF0C
     \u53EA\u6539\u5916\u5C42 div / a \u4F1A\u88AB\u5B83\u81EA\u5DF1\u90A3\u4E00\u5C42\u538B\u56DE\u53BB\uFF1B\u5B9E\u6D4B\u4E09\u5C42\u9F50\u4E0A + !important \u624D\u771F\u7684\u751F\u6548\u3002
   \u26A0 \u53EA\u6539 color \u4E0D\u5199 fill: \u4E09\u4E2A\u56FE\u6807\u7684 svg \u6839\u90FD\u662F fill="currentColor"\uFF0C\u5B50\u5143\u7D20(path/g/rect/defs/clipPath)
     \u65E0 fill \u5C5E\u6027 \u2192 \u6539 color \u5373\u5168\u94FE\u7EE7\u627F\uFF08\u5B9E\u6D4B\u5185\u90E8 path/g/rect \u5168\u90E8\u8DDF\u968F\u53D8\u767D\uFF09\u3002
   \u26A0 \u4E0D\u52A8\u300C\u8FD4\u56DE\u300D\u6309\u94AE: \u5B83\u5DF2\u88AB\u98DE\u725B\u7684 .semi-always-dark \u4FDD\u8BC1\u6052\u767D\uFF0C\u672C\u6BB5\u9009\u62E9\u5668\u4E5F\u547D\u4E0D\u4E2D\u5B83\u3002
   \u26A0 \u5FC5\u987B\u7528 body.fnos-beautify \u95E8\u63A7\uFF08= \u4EC5\u8BE6\u60C5\u9875\uFF09: \u9996\u9875\u9876\u680F\u5B9E\u6D4B**\u6CA1\u6709**\u90A3\u5C42\u9ED1\u6E10\u53D8
     \uFF08\u80CC\u666F\u662F bg-[var(--semi-color-bg-1)]\uFF0C\u6D45\u8272\u4E3B\u9898\u4E0B\u4E3A\u767D\uFF09\uFF0C\u6DF1\u56FE\u6807\u914D\u767D\u5E95\u662F\u6B63\u786E\u7684\uFF0C\u5168\u5C40\u6539\u4F1A\u6539\u574F\u9996\u9875\u3002
   \u26A0 \u4E0E glassUI \u65E0\u51B2\u7A81: \u73BB\u7483\u6A21\u5F0F\u5BF9\u9876\u680F\u662F\u6392\u9664/\u900F\u660E\u5316\u89C4\u5219\uFF08[data-fnos-clear=1] / [class*=z-20] / z-10\uFF09\uFF0C
     \u4E0D\u4F1A\u7ED9\u9876\u680F\u52A0\u6D45\u8272\u78E8\u7802 \u2192 \u6052\u6697\u80CC\u666F\u5728\u73BB\u7483\u5F00\u5173\u4E24\u79CD\u72B6\u6001\u4E0B\u90FD\u6210\u7ACB\u3002
   \u9009\u62E9\u5668\u7528\u5C5E\u6027\u5B50\u4E32\uFF08class*="h-[80px]"\uFF09\u800C\u975E .h-[80px]: \u907F\u5F00 Tailwind \u4EFB\u610F\u503C\u7684\u65B9\u62EC\u53F7\u8F6C\u4E49\u3002 */
body.fnos-beautify div[class*="h-[80px]"][class*="top-0"] div[class*="gap-4"][class*="lg:!hidden"],
body.fnos-beautify div[class*="h-[80px]"][class*="top-0"] div[class*="gap-4"][class*="lg:!hidden"] a,
body.fnos-beautify div[class*="h-[80px]"][class*="top-0"] div[class*="gap-4"][class*="lg:!hidden"] svg{
  color:var(--fnos-topbar-fg) !important;
}

/* ===== L. \u8BE6\u60C5\u9875\u4E0A\u90E8\u906E\u7F69 \u2192 \u5C01\u9762\u53D6\u8272\u7684\u73BB\u7483\uFF08lc-990\uFF09=====
   \u8BC9\u6C42(\u7528\u6237\u539F\u8BDD)\uFF1A\u300C\u4E8C\u7EA7\u8BE6\u60C5\u9875\u91CC\u4E0A\u90E8\u7684\u906E\u7F69\u592A\u4E11\u4E00\u4E0D\u597D\u770B\u6539\u6210\u5C01\u9762\u53D6\u8272\u7684\u73BB\u7483\u6837\u5F0F\u300D\u3002
   \u300C\u4E11\u300D\u662F\u91CF\u5F97\u51FA\u6765\u7684 \u2014\u2014 \u539F\u751F\u4E24\u5C42\u906E\u7F69\u8272\u503C\u5168\u662F\u786C\u7F16\u7801\u4E2D\u6027\u8272\uFF0C\u4E14\u5DE6\u53F3\u660E\u6697\u4E25\u91CD\u4E0D\u5747
   (\u6D3B\u4F53 /v/tv/season/<id>\uFF0C\u6D45\u8272\u4E3B\u9898\uFF0C\u540C\u4E00\u884C y=41 \u4E0A\u7684\u767D\u5B57\u5BF9\u6BD4\u5EA6)\uFF1A
     \u9876\u680F 80px \u9ED1\u6E10\u53D8 + hero \u7684 .gradient-for-full(\u4E24\u5C42 25,25,26)
     \u2192 \u5DE6\u4FA7\u56FE\u6807\u533A 12.23(\u5C01\u9762\u8272\u88AB\u5403\u5230\u6B7B\u9ED1)\uFF0C\u53F3\u4FA7\u6309\u94AE\u7EC4\u53EA\u5269 4.50(\u51E0\u4E4E\u6CA1\u538B\u6697)\u3002
   \u6362\u6210\u5C01\u9762\u540C\u8272\u7CFB\u540E\u540C\u4E00\u6279\u91C7\u6837\u70B9\u6536\u655B\u5230 9.72~11.00\uFF0C\u6807\u9898\u300C\u7B2C 1 \u5B63\u300D8.92\u3002
   tint \u6765\u6E90\uFF1AheroTint.ts \u4ECE hero \u5267\u7167\u53D6\u4E3B\u8272\u6876\uFF0C\u628A HSL \u4EAE\u5EA6\u538B\u5230 L<=0.20(\u53EA\u538B\u4E0D\u63D0\u3001H/S \u539F\u503C\u4FDD\u7559)\uFF0C
     \u5199\u6210 body \u4E0A\u7684 --fnos-hero-tint\u3002\u53D6\u8272\u5931\u8D25\u65F6\u8BE5\u53D8\u91CF\u4E0D\u5B58\u5728 \u2192 \u4E0B\u9762\u6BCF\u4E2A var() \u7684\u7B2C\u4E8C\u53C2\u6570
     \u7CBE\u786E\u56DE\u843D\u5230\u98DE\u725B\u539F\u751F\u7684 25,25,26\uFF0C\u5373\u4F18\u96C5\u964D\u7EA7(\u53D8\u91CF\u5728/\u7F3A\u5931\u4E24\u6001\u5747\u5DF2\u5B9E\u6D4B)\u3002

   \u26A0 \u4E09\u4E2A\u8BBE\u8BA1\u8981\u70B9\uFF0C\u6BCF\u6761\u90FD\u6709\u5B9E\u6D4B\u4F9D\u636E\uFF0C\u6539\u52A8\u524D\u52A1\u5FC5\u8BFB\uFF1A
   \u2460 tint \u5E95\u8272 / \u78E8\u7802 / \u6E10\u9690 mask **\u4E09\u8005\u5168\u653E ::before**\uFF0C\u4E0D\u653E bar \u672C\u4F53\u3002
      mask \u4F1A\u88C1\u6389\u5143\u7D20\u81EA\u5DF1\u7684\u6574\u4E2A\u6E32\u67D3\u5B50\u6811 \u2014\u2014 bar \u5185\u53EF\u89C1\u5185\u5BB9\u6700\u4F4E\u5230 y=62(78%)\u3001\u6E10\u9690\u4ECE 58% \u8D77\uFF0C
      \u82E5\u628A mask \u52A0\u5728 bar \u672C\u4F53\u4E0A\uFF0C\u56FE\u6807\u4E0B\u6CBF\u4F1A\u88AB\u4E00\u8D77\u6DE1\u51FA\u3002\u4F2A\u5143\u7D20\u7684 mask \u53EA\u88C1\u5B83\u81EA\u5DF1\u3002
      \u53E6 ::before \u662F z-auto\uFF0C\u800C bar \u7684\u5185\u5BB9\u5BB9\u5668\u5E26 z-20 \u2192 \u78E8\u7802\u5728\u5185\u5BB9\u4E4B\u4E0B\uFF0C\u56FE\u6807\u4E0D\u4F1A\u88AB\u6A21\u7CCA\u3002
   \u2461 \u7528 mask \u6E10\u9690\uFF0C\u800C\u4E0D\u662F\u8BA9 background \u7684 alpha \u6E10\u9690\u5230 0\uFF1A
      \u56FE\u6807\u533A(y=23..59)\u7684 tint alpha \u56E0\u6B64\u6052\u5B9A\u5728\u9876\u503C\uFF0C\u5BF9\u6BD4\u5EA6\u4ECE\u65E9\u524D\u6807\u5B9A\u7684 4.23 \u63D0\u5347\u5230\u4E24\u4F4D\u6570\u3002
      \u82E5\u6CBF\u7528 alpha .72\u21920 \u90A3\u79CD\u5F62\u72B6\uFF0C\u56FE\u6807\u4E2D\u5FC3\u53EA\u5269 .351\uFF0C\u4EAE\u5267\u7167\u900F\u4E0A\u6765 \u2192 \u5BF9\u6BD4\u5EA6\u66B4\u8DCC\u5230 1.80~1.92\u3002
      \u9876\u503C\u53D6 **1** \u800C\u4E0D\u662F .92\uFF0C\u662F lc-992 \u7684\u63A5\u7F1D\u8981\u6C42(\u89C1 M \u6BB5)\uFF1Ay=0..31 \u7684\u6807\u9898\u680F\u94FA\u540C\u8272\u7CFB\u5E95\u8272\u540E\uFF0C
      \u53EA\u6709\u6761\u9996\u884C(y=32)\u4E5F\u662F\u7EAF tint\uFF0C\u4E24\u884C\u624D\u80FD\u5BF9\u4EFB\u610F x \u6052\u7B49 \u2192 \u63A5\u7F1D 1.0000(\u73B0\u72B6\u767D\u6761\u662F 9.8232)\u3002
      \u4EFB\u4F55 <1 \u7684\u9876\u503C\u90FD\u4F1A\u8BA9\u63A5\u7F1D\u968F\u5C01\u9762\u660E\u6697\u6F02\u79FB(\u5B9E\u6D4B .98\u21921.0306\u3001.96\u21921.0623)\u3002
      \u4EE3\u4EF7\u662F\u51C0\u6536\u76CA\uFF1A\u56FE\u6807\u884C y=41 \u767D\u5B57\u5BF9\u6BD4\u5EA6\u4ECE 9.35~10.62(1.14x \u843D\u5DEE)\u6536\u655B\u5230 **11.06~11.32(1.02x)**\uFF0C
      12 \u79CD\u73AF\u5883(\u660E\u6697 \xD7 \u73BB\u7483\u5F00\u5173 \xD7 \u684C\u9762\u9ED1/\u4E2D\u7070/\u767D)\u5B8C\u5168\u4E00\u81F4\uFF1B\u73BB\u7483\u6761\u5916\u89C2\u6700\u5927\u6539\u53D8\u4EC5 15/255\u3002
      \u6E10\u9690\u6BB5(y=78..110)\u9010\u884C\u4EAE\u5EA6\u5256\u9762\u7684\u6700\u5927\u9006\u5411\u6B65\u957F 0.0449\uFF0C\u800C\u5E95\u5C42\u5C01\u9762\u81EA\u8EAB\u5728\u540C\u4E00\u6BB5\u5C31\u6709 0.0574
      \u2192 \u9006\u5411\u8D77\u4F0F\u662F\u5C01\u9762\u5185\u5BB9\u7EE7\u627F\u6765\u7684\uFF0Ctint \u8986\u76D6\u53CD\u800C\u628A\u5B83\u538B\u5E73\u4E86\uFF1B\u9876\u503C .92\u21921 \u5BF9\u5B83\u7684\u5F71\u54CD\u53EA\u6709 0.0001\u3002
   \u2462 bar \u672C\u4F53\u53EA\u6E05 background-image\uFF0C**\u4E0D\u52A8 background-color**(\u5B83\u672C\u6765\u5C31\u662F rgba(0,0,0,0))\uFF1A
      embyWall.ts \u7684 [lc-925] \u56FE\u6807\u53CD\u8272\u9760 elementsFromPoint \u9010\u5C42\u8BFB backgroundColor / backgroundImage
      \u91C7\u6837\u80CC\u666F\u4EAE\u5EA6\uFF0C\u800C\u4F2A\u5143\u7D20\u4E0D\u53C2\u4E0E elementsFromPoint \u2192 \u91C7\u6837\u8DEF\u5F84\u4E0E\u672C\u6BB5\u6539\u52A8\u4E4B\u524D\u5B8C\u5168\u4E00\u81F4\uFF0C
      \u4ECD\u6052\u547D\u4E2D hero \u7684\u5B9E\u5FC3 rgb(25,25,26) \u800C\u5224\u300C\u6697\u5E95 \u2192 \u56FE\u6807\u5237\u767D\u300D\uFF0C\u4E0E\u8FD9\u91CC\u7684\u6697 tint \u81EA\u6D3D\u3002

   \u26A0 \u9009\u62E9\u5668\u5B89\u5168\u6027\uFF1A\u9996\u9875\u5B9E\u6D4B**\u4E0D\u5B58\u5728** div[class*="h-[80px]"][class*="top-0"]
     (\u9996\u9875\u9876\u680F\u662F\u53E6\u4E00\u4E2A\u5143\u7D20 relative.z-[2].h-[80px].bg-[var(--semi-color-bg-1)]\uFF0C\u5B9E\u5FC3\u767D\u5E95\u3001\u4E0D\u5E26 top-0)\uFF0C
     \u4E24\u4E2A\u906E\u7F69\u7C7B .gradient-for-full / .gradient \u5728\u9996\u9875\u6570\u5747\u4E3A 0\u3001\u4E09\u79CD hero \u4E5F\u90FD\u4E0D\u5B58\u5728
     \u2192 \u518D\u53E0\u52A0 body.fnos-beautify \u95E8\u63A7(\u9996\u9875\u65E0 hero\uFF0C\u8BE5 class \u6C38\u4E0D\u4F1A\u52A0) = \u53CC\u91CD\u5B89\u5168\u3002
   \u26A0 \u4E0D\u65B0\u589E\u4EFB\u4F55 class \u540D(\u5168\u8D70 ::before + \u65E2\u6709\u5C5E\u6027\u9009\u62E9\u5668) \u2192 \u65E0\u9700\u8FC7 glassUI \u7684\u5B50\u4E32 token \u6E05\u5355\u3002
   \u26A0 \u523B\u610F\u4E0D\u78B0 hero \u672C\u4F53\u5E95\u8272 bg-[var(--semi-color-bg-1)] = rgb(25,25,26)\uFF1A\u5B83\u88AB\u6574\u5757\u4E0D\u900F\u660E\u5267\u7167
     100% \u8986\u76D6\uFF0C\u6539\u4E86\u770B\u4E0D\u51FA\u533A\u522B\uFF1B\u800C .semi-always-dark \u5168\u6587\u6863\u6709 5 \u4E2A(\u53E6 4 \u4E2A\u662F 36x36 \u5C0F\u56FE\u6807)\uFF0C
     \u591A\u4E00\u6761 !important \u53BB\u8986\u76D6 Semi \u5168\u5C40 token \u6709\u8BEF\u4F24\u98CE\u9669\u3002tint \u7F3A\u5931\u65F6 fallback \u6070\u597D\u4E5F\u662F 25,25,26\u3002
   \u26A0 \u8FD9\u662F\u672C\u6587\u4EF6**\u552F\u4E00**\u4E00\u5904 backdrop-filter(\u7834\u4F8B\u8BF4\u660E\u89C1\u6587\u4EF6\u5934\u7B2C 7 \u6761)\uFF1A\u9762\u79EF\u4EC5 820x80\u3001\u53EA\u5728\u8BE6\u60C5\u9875\u3001
     \u4E0D\u968F\u6EDA\u52A8\u91CD\u7B97\u3002bar \u7684\u7956\u5148\u94FE 7 \u5C42\u5B9E\u6D4B\u96F6 filter/transform/opacity/mask/will-change/contain/
     isolation/perspective \u2192 \u4E0D\u7834\u574F backdrop root\uFF0C\u78E8\u7802\u80FD\u771F\u7684\u91C7\u5230 hero \u5267\u7167\u3002 */
body.fnos-beautify div[class*="h-[80px]"][class*="top-0"]{
  background-image:none !important;
}
body.fnos-beautify div[class*="h-[80px]"][class*="top-0"]::before{
  content:''; position:absolute; inset:0; pointer-events:none;
  background-image:linear-gradient(to bottom,
    rgba(var(--fnos-hero-tint, 25,25,26), 1) 0%,
    rgba(var(--fnos-hero-tint, 25,25,26), .86) 100%);
  backdrop-filter:blur(18px) saturate(1.5);
  -webkit-backdrop-filter:blur(18px) saturate(1.5);
  -webkit-mask-image:linear-gradient(to bottom, #000 0%, #000 58%, transparent 97%);
  mask-image:linear-gradient(to bottom, #000 0%, #000 58%, transparent 97%);
}
/* hero \u906E\u7F69\uFF1A\u4E24\u5C42\u6E10\u53D8\u7684 alpha \u4E0E\u8272\u6807\u4F4D\u7F6E**\u4E00\u5B57\u4E0D\u6539**\uFF0C\u53EA\u628A 25,25,26 \u6362\u6210 tint\u3002
   \u90A3\u5957 alpha \u5F62\u72B6\u662F\u6709\u529F\u80FD\u76EE\u7684\u7684(\u4FDD\u4F4F x=292 \u8D77\u7684\u767D\u8272\u6807\u9898/\u5B63/\u96C6/\u5E74\u4EFD)\uFF0C\u52A8\u5B83\u5C31\u52A8\u53EF\u8BFB\u6027\u3002
   \u8FD9\u91CC\u4E0D\u52A0\u78E8\u7802\uFF1A\u7528\u6237\u8981\u7684\u662F\u5C01\u9762\u5267\u7167\u4FDD\u6301\u6E05\u6670\uFF0C\u78E8\u7802\u53EA\u5728\u9876\u680F\u90A3\u4E00\u6761(Apple / Netflix \u7684\u9876\u680F\u505A\u6CD5)\u3002 */
body.fnos-beautify ${HERO} .gradient-for-full{
  background-image:
    linear-gradient(90deg,
      rgba(var(--fnos-hero-tint, 25,25,26), .96) 0%,
      rgba(var(--fnos-hero-tint, 25,25,26), .74) 28%,
      rgba(var(--fnos-hero-tint, 25,25,26), .38) 58%,
      rgba(var(--fnos-hero-tint, 25,25,26), .08) 100%),
    linear-gradient(0deg,
      rgba(var(--fnos-hero-tint, 25,25,26), 1) 0%,
      rgba(var(--fnos-hero-tint, 25,25,26), .94) 22%,
      rgba(var(--fnos-hero-tint, 25,25,26), .76) 54%,
      rgba(var(--fnos-hero-tint, 25,25,26), .18) 100%) !important;
}
/* Series \u4E00\u7EA7\u9875\u7684\u906E\u7F69\u662F**\u53E6\u4E00\u4E2A\u7C7B\u540D**\uFF1A.gradient\uFF08\u7EC4\u4EF6 Zse \u6E32\u67D3\u7684
   div.gradient.absolute.bottom-0.left-0.h-[45%].w-full\uFF09\u3002\u4E09\u70B9\u90FD\u4E0E\u4E0A\u9762\u90A3\u6761\u4E0D\u540C \u2014\u2014
   \u7C7B\u540D\u4E0D\u540C\u3001\u53EA\u6709\u4E00\u5C42\u6E10\u53D8\uFF08\u4E0D\u662F\u4E24\u5C42\uFF09\u3001\u51E0\u4F55\u662F\u8D34\u5E95 45% \u9AD8\uFF08\u4E0D\u662F size-full \u6574\u5757 hero\uFF09
   \u2192 \u5FC5\u987B\u5355\u72EC\u4E00\u6761\u89C4\u5219\uFF0C\u4E0A\u9762\u90A3\u6761\u5BF9\u5B83\u96F6\u547D\u4E2D\u3002
   \u8272\u6807\u4F4D\u7F6E\u4E0E alpha \u5F62\u72B6\u7167\u6284\u98DE\u725B\u539F\u751F CSS \u539F\u6587\u4E00\u5B57\u4E0D\u6539\uFF1A
     .gradient{background:linear-gradient(0deg, rgba(var(--semi-grey-1),1) 0%, 1 18%, .92 42%, .64 72%, 0 100%)}
   \u53EA\u628A var(--semi-grey-1) \u6362\u6210 tint\u3002--semi-grey-1 \u5728 hero \u5B50\u6811\u91CC\u6052\u89E3\u6790\u4E3A 25,25,26
   \uFF08.semi-always-dark \u5F3A\u5236\u6697\u8272 token\uFF0C\u6D45\u8272\u4E3B\u9898\u4E0B\u4E5F\u662F\uFF0Clc-990 \u6D3B\u4F53\u5B9E\u6D4B\u5DF2\u8BC1\uFF09\u2192 fallback \u503C\u4E00\u81F4\u3002
   \u6807\u9898\u843D\u70B9\u5DF2\u6838\u7B97\uFF1A\u6807\u9898\u5757\u5728 bottom-[30px]\uFF08logo h-84 + gap-30 + h2 text-60\uFF09\uFF0C
   \u6362\u7B97\u5230\u8FD9\u6761 252px \u9AD8\u7684\u6E10\u53D8\u91CC\uFF0Ch2 \u5904\u4E8E alpha .92~1 \u7684\u533A\u6BB5\uFF1Btint \u7684 HSL \u4EAE\u5EA6\u9501\u5728 L<=0.20
   \u2192 \u767D\u6807\u9898\u5BF9\u6BD4\u5EA6 >=8.9\uFF0C\u4E0E lc-990 \u5BF9 Season \u9875\u6807\u5B9A\u7684 8.92 \u540C\u6863\u3002
   \u26A0 \u7C7B\u540D\u9009\u62E9\u5668 .gradient \u5FC5\u987B\u7559\u5728 ${HERO} \u540E\u4EE3\u4F4D\u7F6E\uFF1A\u5B83\u592A\u901A\u7528\uFF0C\u8131\u79BB hero \u4F5C\u7528\u57DF\u4F1A\u8BEF\u4F24\u522B\u5904\u3002
   \u26A0 \u7528 background-image \u8986\u76D6\u539F\u751F\u7684 background \u7B80\u5199\uFF08!important \u53EA\u538B\u7B80\u5199\u91CC\u7684 image \u5206\u91CF\uFF09\uFF0C
     \u4E0E\u4E0A\u9762\u90A3\u6761 .gradient-for-full \u7684\u5199\u6CD5\u4E00\u81F4\uFF0C\u90A3\u6761\u5DF2\u6D3B\u4F53\u5B9E\u6D4B\u751F\u6548\u3002 */
body.fnos-beautify ${HERO} .gradient{
  background-image:linear-gradient(0deg,
    rgba(var(--fnos-hero-tint, 25,25,26), 1) 0%,
    rgba(var(--fnos-hero-tint, 25,25,26), 1) 18%,
    rgba(var(--fnos-hero-tint, 25,25,26), .92) 42%,
    rgba(var(--fnos-hero-tint, 25,25,26), .64) 72%,
    rgba(var(--fnos-hero-tint, 25,25,26), 0) 100%) !important;
}

/* ===== M. \u7A97\u53E3\u6807\u9898\u680F(32px \u5B89\u5168\u533A)\u8DDF\u968F\u5C01\u9762\u53D6\u8272\uFF08lc-992\uFF09=====
   \u8BC9\u6C42(\u7528\u6237\u539F\u8BDD)\uFF1A\u300C\u6574\u4E2A\u8F6F\u4EF6\u9876\u90E8\u7684\u63A7\u4EF6\u6837\u5F0F\u8DDF\u968F\u53D6\u8272\uFF0C\u4E0D\u8981\u4E00\u76F4\u4E3A\u767D\u8272\u300D\uFF0C\u5E76\u9644\u622A\u56FE\u6307\u660E\u5BF9\u8C61\u662F
   Electron \u53F3\u4E0A\u89D2 min/max/close \u63A7\u5236\u680F(titlebar.ts \u6CE8\u5165\u7684 #custom-titlebar\uFF0Cy=0..31)\u3002

   \u300C\u4E00\u76F4\u4E3A\u767D\u8272\u300D\u662F\u91CF\u5F97\u51FA\u6765\u7684\uFF0C\u800C\u4E14\u6BD4\u7528\u6237\u63CF\u8FF0\u7684\u66F4\u4E25\u91CD\uFF1A
   \xB7 titlebar.ts \u65E7\u7248\u628A\u6761\u7684 background **\u65E0\u6761\u4EF6**\u5199\u6B7B transparent(\u6C89\u6D78/\u975E\u6C89\u6D78\u4E24\u6001\u90FD\u4E00\u6837)\uFF0C
     \u4E8E\u662F\u8FD9 32px \u900F\u51FA\u6765\u7684\u662F\u4E3B\u8FDB\u7A0B ACRYLIC_CSS \u786C\u7F16\u7801\u7684\u8FD1\u767D\u4E9A\u514B\u529B rgba(250,244,250,.68)
     + blur(30px)(mainwin.ts:134\uFF0C**\u4E0D\u5206\u4E3B\u9898**)\uFF0C\u518D\u53E0 G \u6BB5 __scrim \u7684 --fnos-scrim-top
     (\u6D45\u8272 rgba(250,250,252,.62)) \u2014\u2014 \u4E24\u5C42\u90FD\u662F\u767D\u7684\u3002B \u6BB5\u53EA\u6E05\u98DE\u725B\u81EA\u5DF1\u7684 bg-1\uFF0C\u4ECE\u6765\u6CA1\u78B0\u8FC7\u8FD9\u5C42\u3002
   \xB7 \u800C\u65E7\u7248 setImmersive \u53C8\u628A\u56FE\u6807\u5199\u6B7B #ffffff \u2192 \u767D\u56FE\u6807\u538B\u5728\u8FD1\u767D\u4E9A\u514B\u529B\u4E0A\u5B9E\u6D4B\u5BF9\u6BD4\u5EA6 **1.02**\uFF0C
     \u5373\u4E09\u4E2A\u7A97\u53E3\u63A7\u4EF6\u5728\u8BE6\u60C5\u9875\u5B9E\u9645\u4E0A\u662F\u770B\u4E0D\u89C1\u7684\u3002
   \xB7 \u53E6\u6709\u4E00\u5904\u771F bug\uFF1Atitlebar.ts \u79C1\u6709\u7684 isDetailPage() \u663E\u5F0F\u6392\u9664 /season/\uFF0C\u800C detail/glass.ts
     \u7684\u540C\u540D\u51FD\u6570\u5305\u542B\u5B83 \u2192 season \u9875(\u672C\u6BB5\u4E3B\u6218\u573A)\u7F8E\u5316\u5DF2\u5957\u7528\u3001L \u6BB5 tint \u73BB\u7483\u6761\u4ECE y=32 \u94FA\u8D77\uFF0C
     \u6807\u9898\u680F\u5374\u8D70\u975E\u6C89\u6D78\u5206\u652F\uFF0C\u767D\u6761\u6B63\u597D\u538B\u5728\u6DF1\u8272\u73BB\u7483\u6B63\u4E0A\u65B9\uFF0C\u5B9E\u6D4B\u63A5\u7F1D **9.8232**\u3002

   \u4FEE\u6CD5(\u65B9\u6848 C\uFF1B12 \u79CD\u73AF\u5883 \xD7 6 \u4E2A\u5019\u9009\u626B\u53C2\u540E\u9009\u5B9A)\uFF1A\u6807\u9898\u680F\u94FA**\u7EAF tint**(alpha 1)\uFF0C
   L \u6BB5\u6761\u9996\u884C alpha \u540C\u6B65\u62AC\u5230 1 \u2192 y=31 \u4E0E y=32 \u5BF9\u4EFB\u610F x \u6052\u7B49\uFF0C\u63A5\u7F1D **1.0000**\u3002
   \u8FD9\u662F\u552F\u4E00\u7CBE\u786E\u89E3\uFF1A\u8981\u8BA9\u4E24\u884C\u6052\u7B49\uFF0C\u5C31\u5FC5\u987B\u8BA9\u4E24\u4FA7\u90FD\u4E0D\u4F9D\u8D56\u80CC\u540E\u7684\u50CF\u7D20\uFF1B\u4EFB\u4F55\u4E00\u4FA7 <1 \u90FD\u4F1A\u968F\u5C01\u9762
   \u660E\u6697\u6F02\u79FB(\u5B9E\u6D4B .98 \u2192 1.0306\u3001.96 \u2192 1.0623\uFF0C\u5747\u8D85 1.03 \u7684\u5927\u5E73\u5766\u8272\u5757 Weber \u9608)\u3002
   \u767D\u56FE\u6807\u5BF9\u6BD4\u5EA6 **11.06~11.32**(1.02x \u843D\u5DEE\uFF0C\u5168\u90E8\u9AD8\u4E8E AAA 7)\u3002

   \u26A0 \u4E09\u4E2A\u5B9E\u73B0\u8981\u70B9\uFF0C\u6539\u52A8\u524D\u52A1\u5FC5\u8BFB\uFF1A
   \u2460 \u5E95\u8272\u753B\u5728 ::before\uFF0C\u4E0D\u753B\u5728\u6761\u672C\u4F53\uFF1AglassUI.ts \u7684
      html[data-fntv-glass] .fnos-tv-page body > div{background:transparent!important}
      \u76F4\u63A5\u547D\u4E2D #custom-titlebar(\u5B83\u5C31\u662F body \u7684\u76F4\u63A5\u5B50 div)\uFF0C\u73BB\u7483\u6A21\u5F0F\u4E0B\u4F1A\u628A\u672C\u4F53\u5237\u6210\u900F\u660E\u3002
      \u4F2A\u5143\u7D20\u4E0D\u88AB\u90A3\u6761\u89C4\u5219\u5339\u914D \u2014\u2014 \u4E0E glassUI.ts:142 \u81EA\u5DF1\u8BB0\u7684 lc-526~530 \u6559\u8BAD\u4E00\u81F4\uFF1A
      \u8BA9\u9009\u62E9\u5668\u6839\u672C\u4E0D\u5339\u914D\uFF0C\u800C\u4E0D\u662F\u5199\u66F4\u9AD8\u7279\u5F02\u6027\u7684 !important \u53BB\u5BF9\u6297\u3002
   \u2461 \u9009\u62E9\u5668\u951A data-fntv-tb(titlebar.ts \u6253\u7684\u6807\u8BB0)\u800C\u4E0D\u662F\u951A id\uFF1A\u539F\u751F\u9875\u5206\u652F\u590D\u7528\u540C\u4E00\u4E2A
      #custom-titlebar\uFF0C\u5F62\u6001\u5374\u662F\u53F3\u4E0A\u89D2\u6D6E\u52A8\u5706\u5F62\u6309\u94AE\u7EC4(\u81EA\u5E26\u6DF1\u8272\u78E8\u7802\u5E95)\u3002injectTitleBar \u53EA\u5728
      OnReady \u8DD1\u4E00\u6B21\u4E14\u88AB getElementById \u6321\u4F4F\uFF0C\u6240\u4EE5\u300C\u5F00\u673A\u505C\u5728\u767B\u5F55\u9875 \u2192 \u767B\u5F55\u540E\u8FDB TV \u9875\u300D\u8FD9\u6761\u8DEF\u5F84\u4E0A
      \u6761\u6839\u672C\u4E0D\u4F1A\u518D\u5EFA\uFF0C\u53EA\u8BA4 id \u5C31\u4F1A\u628A\u6D6E\u52A8\u6309\u94AE\u7EC4\u5F53\u6761\u6765\u5237\u3002
   \u2462 **\u523B\u610F\u4E0D\u52A0 backdrop-filter**\uFF1A\u5E95\u8272\u5DF2\u662F alpha 1 \u7684\u7EAF tint\uFF0C\u6A21\u7CCA\u8D21\u732E\u6052\u4E3A\u96F6\uFF0C\u52A0\u4E86\u53EA\u662F\u767D\u70E7 GPU\u3002
      \u5168\u6587\u6863 backdrop-filter \u4ECD\u6070\u597D 1 \u5C42(L \u6BB5\u90A3\u6761)\uFF0C\u5B88\u4F4F\u6587\u4EF6\u5934\u7B2C 7 \u6761\u7684\u4F4E GPU \u7EA6\u675F\u3002

   \u56FE\u6807\u8272\u4E0E hover \u4E0D\u5728\u8FD9\u91CC\u5199\u6B7B\u989C\u8272\uFF0C\u800C\u662F\u91CD\u5B9A\u4E49 theme.ts \u90A3\u6279 --fnos-titlebar-* \u53D8\u91CF\uFF1A
   \u53D8\u91CF\u58F0\u660E\u5728 body \u4E0A\u3001\u6309\u7EE7\u627F\u5C31\u8FD1\u751F\u6548\uFF0C\u538B\u8FC7 theme.ts \u58F0\u660E\u5728 :root / html.dark \u4E0A\u7684\u540C\u540D\u53D8\u91CF\uFF0C
   titlebar.ts \u6CE8\u5165\u7684\u6837\u5F0F\u8868\u6D88\u8D39\u540C\u540D\u53D8\u91CF\u5373\u81EA\u52A8\u8DDF\u968F \u2192 \u96F6\u7279\u5F02\u6027\u5BF9\u6297\u3001\u660E\u6697\u53CC\u4E3B\u9898\u540C\u4E00\u6761\u89C4\u5219\u3002
   tint \u6052\u4E3A\u6697\u8272(heroTint.ts \u628A HSL \u4EAE\u5EA6\u4E0A\u9650\u9501\u5728 L<=0.20)\uFF0C\u6545\u56FE\u6807\u6052\u767D\u3001hover \u6052\u767D\u7CFB\uFF0C\u4E0D\u5206\u4E3B\u9898\u3002
   \u53D6\u8272\u5931\u8D25\u65F6 --fnos-hero-tint \u4E0D\u5B58\u5728 \u2192 \u7CBE\u786E\u56DE\u843D 25,25,26\uFF0C\u4E0E L \u6BB5\u7684\u964D\u7EA7\u8DEF\u5F84\u5B8C\u5168\u4E00\u81F4\u3002 */
body.fnos-beautify{
  --fnos-titlebar-icon:#fff;
  --fnos-titlebar-hover-minmax:rgba(255,255,255,.14);
  --fnos-titlebar-hover-close-bg:rgba(232,17,35,.55);
  --fnos-titlebar-hover-close-icon:#fff;
}
body.fnos-beautify #custom-titlebar[data-fntv-tb]::before{
  /* [lc-1027] **\u76F4\u89D2** + \u5916\u6269 2px\uFF1A\u767D\u5F27\u6839\u56E0 = \u672C\u6761\u81EA\u5E26\u7684 16px \u5706\u89D2\u4E0E\u7A97\u53E3\u5706\u89D2\u88C1\u526A\u540C\u5FC3
     \u91CD\u53E0\u3002\u6D3B\u4F53\u5B9E\u8BC1\uFF08\u7EA2\u6761\u67D3\u8272\u5B9E\u9A8C\uFF09\uFF1Amainwin \u2460 \u7684 html overflow:hidden+border-radius:
     16px \u8FDE **fixed \u540E\u4EE3**\u4E00\u8D77\u6309 r16 \u5706\u89D2\u88C1\uFF08\u7ED9\u672C\u6761 radius 18 \u4E5F\u88AB\u88C1\u56DE 16 \u5F27\u7EBF\uFF09\uFF0C
     \u4E8E\u662F\u5F27\u7EBF\u5904\u6709\u4E24\u6761 AA \u6E10\u53D8\u5E26\u53E0\u52A0\u2014\u2014\u672C\u6761\u6E10\u5F31\u5904\u900F\u51FA\u5176\u4E0B\u7C89\u767D\u4E9A\u514B\u529B/L \u6BB5\u91C7\u6837\u7684
     \u6D45\u8272 \u2192 \u7528\u6237\u62A5\u969C\u7684\u300C\u53F3\u4E0A\u89D2\u5706\u89D2\u767D\u7EBF\u300D\u3002
     \u672C\u6761\u6539\u76F4\u89D2\u540E\u8986\u76D6\u5728\u7A97\u53E3\u5185\u5904\u5904=1\uFF0C\u5F27\u7EBF\u4E0A\u53EA\u5269 html \u88C1\u526A\u8FD9\u4E00\u6B21\u53CD\u8D70\u6837\uFF08\u6DF1 tint \u5BF9
     \u900F\u660E\u684C\u9762\uFF09\u2192 \u65E0\u7F1D\u3002\u5916\u6269 2px \u9632\u53F3/\u4E0A\u8FB9\u7F18\u4E9A\u50CF\u7D20\u7F1D\u9699\uFF1B\u5E95\u8FB9\u591A\u51FA\u7684 2px \u843D\u5728 L \u6761
     \u540C\u8272 tint \u533A\uFF08M/L \u63A5\u7F1D\u672C\u5C31\u8981\u6C42\u6052\u7B49\uFF09\uFF0C\u4E0D\u53EF\u89C1\u3002
     \u26A0 \u524D\u7F6E\u4FEE\u590D\uFF08mainwin \u2461\uFF09\uFF1Abody \u539F\u6302\u7684 backdrop-filter \u2260 none \u4F1A\u628A body \u53D8\u6210
       fixed \u540E\u4EE3\u7684\u5305\u542B\u5757\uFF0Cbody \u7684\u5706\u89D2 overflow \u540C\u6837\u88C1\u672C\u6761\u2014\u2014\u5DF2\u79FB\u9664\uFF08\u8BE5 blur \u5728
       \u900F\u660E\u7A97\u53E3\u91CC\u672C\u5C31\u662F\u7A7A\u8F6C\uFF1Abody \u80CC\u540E\u6CA1\u6709\u4EFB\u4F55\u5DF2\u753B\u5185\u5BB9\uFF09\u3002 */
  content:''; position:absolute; inset:-2px; pointer-events:none;
  background:rgba(var(--fnos-hero-tint, 25,25,26), 1);
}

/* ===== N. Series \u4E00\u7EA7\u9875\uFF1A\u6EE1\u5C4F\u6D77\u62A5 + \u5DE6\u4E0B\u89D2\u67D4\u5149\u73BB\u7483\u805A\u7C07\uFF08lc-1010\uFF0C\u7528\u6237\u6307\u5B9A\u65B9\u5411\uFF09=====
   \u8BC9\u6C42(\u7528\u6237\u539F\u8BDD)\uFF1A\u300C\u6574\u4E2A\u6A2A\u5C4F\u6D77\u62A5\u5360\u6EE1\u5168\u5C4F\uFF0C\u5267\u96C6\u4FE1\u606F\u9009\u62E9\u5B63\u6570\u7B49\u4E1C\u897F\u90FD\u653E\u5230\u5DE6\u4E0B\u89D2\u4F60\u6392\u5217\u4E00\u4E0B\uFF0C
   \u6574\u4F53\u6DFB\u52A0\u4E0A\u9AD8\u7EA7\u6750\u8D28\uFF0C\u67D4\u5149\u73BB\u7483\u6837\u5F0F\u3002\u98CE\u683C\u5C3D\u91CF\u8D8B\u5411\u4E8E\u82F9\u679C\u8BBE\u8BA1\u7406\u5FF5\u300D\uFF0C\u540E\u8FFD\u52A0\uFF1A
   \u300C\u73BB\u7483\u8D28\u611F\u4F46\u662F\u4E0D\u8981\u6709\u7EBF\u6761\u611F\uFF0C\u5DE6\u4E0B\u89D2\u5404\u5BB9\u5668\u4E0D\u8981\u6709\u5B9E\u5FC3\u989C\u8272\uFF0C\u8981\u534A\u900F\u7684\u73BB\u7483\u6548\u679C\u300D\uFF0C\u518D\u8FFD\u52A0\uFF1A
   \u300C\u5DE6\u4E0B\u89D2\u5185\u5BB9\u533A\u5E95\u8272\u8FD8\u662F\u5B9E\u5FC3\u7684\uFF0C\u8981\u534A\u900F\u6548\u679C\u53EF\u4EE5\u770B\u5230\u6700\u5E95\u4E0B\u7684\u6A2A\u5C4F\u6D77\u62A5\u56FE\uFF1B\u9876\u90E8\u6709\u4FA7\u8FB9\u680F\u6309\u94AE\u7684
   \u4E00\u6A2A\u5185\u5BB9\u680F\u6709\u6846\u7EBF\u6846\u7684\u611F\u89C9\uFF0C\u505A\u6210\u5168\u900F\u7684\u300D\u3002

   \u5E03\u5C40\u539F\u7406\uFF08\u4E3A\u4EC0\u4E48\u5FC5\u987B JS \u914D\u5408\u4E00\u4E2A\u53D8\u91CF\uFF09\uFF1A
   \u7528\u6237\u8981\u7684\u662F\u300C\u6D77\u62A5\u6EE1\u5C4F + \u4FE1\u606F\u60AC\u6D6E\u5176\u4E0A\u300D\uFF0C\u5373\u805A\u7C07\u5FC5\u987B**\u8131\u79BB\u6587\u6863\u6D41**\u60AC\u6D6E\u5728 hero \u4E0A\uFF0C
   \u800C\u805A\u7C07\u81EA\u4E0B\u800C\u4E0A\u662F \u9762\u677F(\u9AD8\u5EA6\u968F\u5185\u5BB9) \u2192 \u6309\u94AE\u884C \u2192 logo \u2014\u2014 \u540E\u4E24\u8005\u8981\u8D34\u7740\u9762\u677F\u9876\u6CBF\u6392\uFF0C
   \u7EAF CSS \u65E0\u6CD5\u8BA9\u300C\u4E0A\u65B9\u5143\u7D20\u300D\u8D34\u4F4F\u300C\u4E0B\u65B9\u672A\u77E5\u9AD8\u5EA6\u5143\u7D20\u300D\u7684\u9876\u3002\u6545 tmdbCard.ts \u5728\u7CFB\u5217\u9875 settle \u65F6
   \u5B9E\u6D4B\u9762\u677F\u9AD8\u5EA6\u5199 body \u7EA7 --fnos-cluster-h\uFF08\u9762\u677F\u9AD8 + bottom \u504F\u79FB\uFF0CgetComputedStyle \u8BFB\uFF0C
   \u4E0D\u91CD\u590D\u5E38\u91CF\uFF09\uFF0C\u6309\u94AE\u884C/logo \u7684 bottom \u90FD\u7528 var() \u6302\u5728\u5B83\u4E0A\u9762\uFF1B\u7B80\u4ECB\u56DE\u586B\u3001TMDB \u5361\u6302\u8F7D\u3001
   \u7A97\u53E3 resize \u65F6\u91CD\u6D4B\u3002\u53D8\u91CF\u7F3A\u7701\u56DE\u843D 360px\uFF08\u9762\u677F\u5E38\u89C1\u9AD8\u5EA6\uFF09\uFF0CJS \u672A\u8DD1\u65F6\u5E03\u5C40\u4ECD\u6210\u7ACB\u3002

   \u60AC\u6D6E\u5B9E\u73B0\uFF1Acol \u52A0 position:relative + min-height:100vh-32px\uFF1B\u6309\u94AE\u884C absolute\uFF08\u951A wrapper\uFF0C
   wrapper \u56E0\u6309\u94AE\u884C\u8131\u6D41\u800C\u6070\u7B49\u4E8E hero \u9AD8\u5EA6 = \u6EE1\u5C4F\uFF09\uFF1B\u9762\u677F absolute\uFF08\u951A col\uFF0Cbottom:18px\uFF09\u3002
   \u4E09\u8005\u5168\u90E8\u8131\u6D41/\u60AC\u6D6E \u2192 \u9875\u9762\u5185\u5BB9\u53EA\u5269\u6EE1\u5C4F hero \u2192 \u6070\u597D\u4E00\u5C4F\u3001\u65E0\u6EDA\u52A8\u6761\u3002
   \u26A0 \u523B\u610F\u7528 absolute \u800C\u975E fixed\uFF1ApageAnim \u7684\u9875\u9762\u8FC7\u6E21\u4F1A\u5BF9\u89C6\u56FE\u7956\u5148\u52A0 transform\uFF0C
   fixed \u7956\u5148\u5E26 transform \u65F6\u4F1A\u9000\u5316\u4E3A\u76F8\u5BF9\u8BE5\u7956\u5148\u5B9A\u4F4D\uFF08\u4E14\u89C6\u53E3\u8BED\u4E49\u5931\u6548\uFF09\uFF0Cabsolute \u951A\u5B9A col \u4E0D\u53D7\u5F71\u54CD\u3002

   \u67D4\u5149\u73BB\u7483\uFF08\u7528\u6237\u70B9\u540D\uFF1A\u65E0\u7EBF\u6761\u611F\u3001\u65E0\u5B9E\u5FC3\u3001\u534A\u900F\uFF09\uFF1A
   \xB7 \u6750\u8D28 = \u767D\u8272\u9AD8\u5149\u6E10\u53D8(13%\u21921.5% \u5BF9\u89D2) + tint \u534A\u900F\u5E95(.32) + blur(40px) saturate(160%)\uFF0C
     tint \u7528 --fnos-hero-tint\uFF08\u5C01\u9762\u53D6\u8272\uFF0CheroTint.ts\uFF09\u2192 \u73BB\u7483\u6C38\u8FDC\u548C\u6D77\u62A5\u540C\u8272\u7CFB\uFF08Apple vibrancy \u601D\u8DEF\uFF09\u3002
   \xB7 \u65E0\u8FB9\u6846\uFF1Apanel/circle/\u5B63\u5361\u5168\u90E8 border:none\uFF1B\u5361\u5185 I \u6BB5\u5206\u8282\u53D1\u4E1D\u7EBF\u5728\u672C\u9875\u53BB\u9664\uFF08N8\uFF09\uFF1B
     inset \u9AD8\u5149\u4E5F\u7701\u7565\uFF081px \u5185\u63CF\u8FB9\u5C31\u662F\u300C\u7EBF\u6761\u611F\u300D\uFF09\u3002
   \xB7 \u9762\u677F\u4F5C\u7528\u57DF\u5185\u628A Semi \u6587\u672C\u53D8\u91CF\u91CD\u5B9A\u4E49\u4E3A\u6D45\u8272\uFF08\u6750\u8D28\u6052\u6697\uFF0CheroTint \u9501 L<=0.20\uFF09\u2192
     I \u6BB5\u5361\u7247\u6837\u5F0F\u96F6\u6539\u52A8\u81EA\u52A8\u83B7\u5F97\u53EF\u8BFB\u7684\u6D45\u8272\u6587\u5B57\uFF0C\u660E\u6697\u4E3B\u9898\u540C\u4E00\u6761\u89C4\u5219\u3002

   \u4E00\u5C4F\u8BED\u4E49\uFF1A\u539F\u751F\u9875\u6B64\u65F6\u4E5F\u786E\u5B9E\u53EA\u6709 hero+\u9762\u677F\u4E24\u5C42\u5185\u5BB9\uFF08\u5916\u94FE\u884C\u9690\u85CF\uFF0C\u89C1 N7\uFF09\uFF0C\u6EE1\u5C4F\u540E\u65E0\u5185\u5BB9\u88AB\u88C1\u3002 */
/* N1. col \u6EE1\u5C4F\u5BB9\u5668 */
body.fnos-series-panel div[class*="mb-[46px]"][class*="flex flex-col gap-3"]:has(> div > .trim-mc__details--key-version){
  position:relative !important;
  min-height:calc(100vh - 32px) !important;
  margin-bottom:0 !important;
}
/* N2. hero \u6EE1\u5C4F\uFF08\u8986\u76D6 .trim-mc__details--key-version \u7C7B\u81EA\u5E26\u7684 560/576/470/48vh/700 \u5206\u6863\uFF09 */
body.fnos-series-panel .trim-mc__details--key-version{
  height:calc(100vh - 32px) !important;
  min-height:0 !important; max-height:none !important;
}
/* \u5E95\u90E8\u6E10\u53D8\u906E\u7F69\u91CD\u505A\uFF08\u7528\u6237\u7B2C\u4E8C\u8F6E\u53CD\u9988\uFF1A\u300C\u534A\u900F\u6548\u679C\u53EF\u4EE5\u770B\u5230\u6700\u5E95\u4E0B\u7684\u6A2A\u5C4F\u6D77\u62A5\u56FE\u300D+\u300C\u9876\u680F\u5168\u900F\u300D\uFF09\uFF1A
   \u539F\u751F .gradient \u662F\u6574\u5E45\u8D34\u5E95\u6A2A\u5E26\uFF08alpha 1\u21920\uFF0CL \u6BB5\u7167\u6284\uFF09\uFF0C\u73BB\u7483\u540E\u9762\u5168\u662F\u88AB\u538B\u9ED1\u7684\u56FE \u2192 \u73BB\u7483\u53D1\u95F7\u50CF\u5B9E\u5FC3\u3002
   \u6539\u4E3A 25deg \u5BF9\u89D2\u6E10\u9690\uFF1A\u53EA\u62A4\u5DE6\u4E0B\u89D2\u805A\u7C07\u6587\u5B57\u533A\uFF0C\u53F3\u4E0B/\u4E2D\u90E8\u7684\u6D77\u62A5\u5B8C\u5168\u900F\u51FA\u3002
   \u26A0 \u7C7B\u540D\u5199\u4E24\u904D\uFF1AL \u6BB5\u540C\u9009\u62E9\u5668(0,4,0)\u5728\u672C\u6587\u4EF6\u66F4\u65E9\u5904\uFF0C\u8FD9\u91CC\u5FC5\u987B\u6253\u5E73\u540E\u9760\u6E90\u5E8F\u53D6\u80DC\u3002 */
body.fnos-series-panel .trim-mc__details--key-version.trim-mc__details--key-version .gradient{
  height:58% !important;
  background-image:linear-gradient(25deg,
    rgba(var(--fnos-hero-tint, 25,25,26), .62) 0%,
    rgba(var(--fnos-hero-tint, 25,25,26), .34) 30%,
    rgba(var(--fnos-hero-tint, 25,25,26), .10) 55%,
    rgba(var(--fnos-hero-tint, 25,25,26), 0) 75%) !important;
}
/* \u906E\u7F69\u53D8\u8F7B\u540E\uFF0C\u60AC\u6D6E\u6587\u5B57\u9760\u6295\u5F71\u4FDD\u53EF\u8BFB\uFF08\u4E0D\u5F15\u5165\u65B0\u7684\u5E95\u8272/\u6846\uFF09\u3002
   \u53CC\u5C42\u6295\u5F71\uFF1A\u5C0F\u534A\u5F84\u538B\u4EAE\u8FB9\u3001\u5927\u534A\u5F84\u515C\u4EAE\u533A\uFF08genre \u884C\u5728\u4EAE\u90E8\u6D77\u62A5\u4E0A\u5355\u5C42\u4E0D\u591F\uFF09\u3002 */
body.fnos-series-panel ${SERIES_BTNROW} span{
  text-shadow:0 1px 2px rgba(0,0,0,.6), 0 2px 18px rgba(0,0,0,.5) !important;
}
body.fnos-series-panel .trim-mc__details--key-version > [class*="inset-x-[46px]"] img{
  filter:drop-shadow(0 2px 14px rgba(0,0,0,.45));
}
/* N2b. \u9876\u680F\u5168\u900F\uFF08\u7528\u6237\u7B2C\u4E8C\u8F6E\u53CD\u9988\uFF1A\u300C\u9876\u90E8\u6709\u4FA7\u8FB9\u680F\u6309\u94AE\u7684\u4E00\u6A2A\u5185\u5BB9\u680F\u6709\u6846\u7EBF\u6846\u7684\u611F\u89C9\u300D\uFF09\u3002
   L \u6BB5\u7ED9\u9876\u680F ::before \u94FA\u4E86\u53D6\u8272\u73BB\u7483\u6761+\u6E10\u9690 mask\uFF0C\u5728\u6EE1\u5C4F\u6D77\u62A5\u4E0A\u8BFB\u4F5C\u4E00\u6761\u5E26\u4E0B\u8FB9\u7F18\u7684\u6697\u5E26\uFF1B
   \u672C\u9875\u73BB\u7483\u9762\u677F\u5DF2\u627F\u8F7D\u5BF9\u6BD4\u5EA6\uFF0C\u9876\u680F\u6539\u4E3A\u5B8C\u5168\u900F\u660E\uFF0C\u56FE\u6807\u4FDD\u6301 K \u6BB5\u767D\u8272 + drop-shadow \u4FDD\u53EF\u8BFB\u3002 */
body.fnos-series-panel div[class*="h-[80px]"][class*="top-0"]::before{
  content:none !important;
}
body.fnos-series-panel div[class*="h-[80px]"][class*="top-0"] svg{
  filter:drop-shadow(0 1px 6px rgba(0,0,0,.4));
}
/* N2c [lc-1024] \u6807\u9898\u680F(\u6700\u9876 32px \u7A97\u53E3\u63A7\u5236\u6761)\u968F\u9876\u680F\u4E00\u5E76\u5168\u900F + \u6D77\u62A5\u9876\u6EE1\u7A97\u53E3\u3002
   \u7528\u6237\u62A5\u969C\uFF1A\u300C\u6253\u5F00\u4E00\u7EA7\u8BE6\u60C5\u9875\u65F6\uFF0C\u6700\u9876\u4E0A\u7684\u63A7\u5236\u680F\u4E00\u6A2A\u6761\u989C\u8272\u4E0D\u5BF9\u5F88\u7A81\u5140\u300D\u3002
   \u6839\u56E0\uFF1AM \u6BB5\u7ED9\u8BE6\u60C5\u9875\u6807\u9898\u680F\u94FA\u7684\u5B9E\u8272 tint \u6761\u662F\u4E3A\u4E8C\u7EA7\u9875\u8BBE\u8BA1\u7684 \u2014\u2014 \u5F7C\u5904 L \u6BB5\u9876\u680F\u73BB\u7483\u6761
   \u9996\u884C alpha \u6070\u4E3A 1\uFF0Cy=31/32 \u4E24\u884C\u5BF9\u4EFB\u610F x \u6052\u7B49(\u63A5\u7F1D 1.0000)\uFF1B\u672C\u9875\u9876\u680F\u5DF2\u88AB N2b \u5168\u900F\uFF0C
   M \u6761\u5B64\u60AC\u5728\u6EE1\u5C4F\u6D77\u62A5\u4E0A\u65B9\uFF0C\u6761\u8272(\u5C01\u9762\u53D6\u8272\u7684\u6697\u8272\u8C03)\u4E0E\u6D77\u62A5\u9876\u90E8\u50CF\u7D20\u65E0\u5173 \u2192 \u8BFB\u4F5C\u4E00\u6761\u5F02\u7269\u3002
   \u82E5\u53EA\u6458\u6761\u4E0D\u8865\u56FE\uFF0Cy=0..31 \u9732\u7684\u662F body \u8FD1\u767D\u4E9A\u514B\u529B(\u975E\u73BB\u7483\u6001)/\u684C\u9762\xB7\u73AF\u5883\u5149\u5E95(\u73BB\u7483\u6001)\uFF0C
   \u4F9D\u65E7\u662F\u4E00\u6761\u6A2A\u5E26\u3002\u2234 \u6458\u6761 + \u6D77\u62A5\u4E0A\u63D0 32px \u5403\u6EE1\u5B89\u5168\u533A(height 100vh + margin-top:-32px)\uFF0C
   \u6761\u533A\u80CC\u540E\u5C31\u662F\u6D77\u62A5\u5EF6\u7EED\uFF0C\u6574\u7A97\u4E00\u5F20\u56FE\u771F\u6B63\u6EE1\u5C4F\uFF1B\u7A97\u53E3\u63A7\u5236\u952E\u6CBF\u7528 M \u6BB5\u767D\u8272\u56FE\u6807 +
   N2b \u540C\u6B3E drop-shadow \u4FDD\u53EF\u8BFB(\u4E0E\u9876\u680F\u56FE\u6807\u540C\u5F85\u9047)\u3002
   \u51E0\u4F55\u96F6\u4F4D\u79FB\u6838\u7B97\uFF1Abtn row/panel \u5168\u90E8 bottom \u951A\u5B9A wrapper/col \u5E95(y=100vh)\uFF0Chero \u8D1F margin
   \u53EA\u8BA9\u5176\u53EF\u89C1\u9876\u8FB9\u4E0A\u79FB(wrapper \u9AD8 = hero margin box 100vh-32 \u4E0D\u53D8\uFF0Chero \u89C6\u89C9\u6EA2\u51FA wrapper \u9876
   32px\uFF0Ccol/wrapper \u5747 overflow \u53EF\u89C1)\uFF0C\u60AC\u6D6E\u805A\u7C07\u4F4D\u7F6E\u4E00\u4E2A\u50CF\u7D20\u90FD\u4E0D\u52A8\u3002 */
/* [lc-1030] \u6458\u6761\u9650\u5B9A**\u975E\u73BB\u7483\u6A21\u5F0F**\uFF1A\u73BB\u7483\u6A21\u5F0F\u4E0B\u4FDD\u7559 M \u6BB5\u81EA\u52A8\u53D6\u8272\u6761\u5E76\u78E8\u7802\u5316\uFF08P1\uFF0C\u7528\u6237\u8981\u6C42
   \u300C\u6539\u6210\u81EA\u52A8\u53D6\u8272\u4FDD\u8BC1\u534F\u8C03\u6027\u300D\u2014\u2014\u88F8\u6D77\u62A5+\u767D\u7A97\u63A7\u952E\u5728\u6D45\u8272\u6D77\u62A5\u4E0A\u4E0D\u534F\u8C03\uFF09\uFF0C\u89C1\u6587\u4EF6\u672B P \u6BB5\u3002 */
html:not([data-fntv-glass]) body.fnos-series-panel #custom-titlebar[data-fntv-tb]::before{
  content:none !important;
}
body.fnos-series-panel .trim-mc__details--key-version{
  height:100vh !important;
  margin-top:-32px !important;
}
body.fnos-series-panel #custom-titlebar[data-fntv-tb] button svg{
  filter:drop-shadow(0 1px 6px rgba(0,0,0,.4));
}
/* N3. logo \u4E0A\u79FB\u5230\u6309\u94AE\u884C\u4E0A\u65B9\uFF0818 \u9762\u677F\u5E95\u8DDD + 12 \u95F4\u9699 + 54 \u6309\u94AE\u884C + 16 \u95F4\u9699 = \u6302\u5728 var \u4E0A\u65B9 100px\uFF09 */
body.fnos-series-panel .trim-mc__details--key-version > [class*="inset-x-[46px]"][class*="bottom-[30px]"]{
  bottom:calc(var(--fnos-cluster-h, 360px) + 100px) !important;
}
/* N4. \u6309\u94AE\u884C\u60AC\u6D6E\uFF08wrapper \u8131\u6D41\u540E\u9AD8\u5EA6=hero\uFF0Cbottom:0 \u5373\u89C6\u53E3\u5E95\uFF09 */
body.fnos-series-panel ${SERIES_BTNROW}{
  position:absolute !important;
  bottom:calc(var(--fnos-cluster-h, 360px) + 30px) !important;
  left:26px !important;
  width:min(1020px, calc(100vw - 52px)) !important;
  padding:0 20px !important; margin:0 !important;
  box-sizing:border-box !important; z-index:3 !important;
}
/* \u6309\u94AE\u884C\u6052\u6697\u80CC\u666F\uFF08\u6D77\u62A5\u5E95\u90E8\u6E10\u53D8\uFF09\u2192 \u6587\u5B57/\u56FE\u6807\u7EDF\u4E00\u6D45\u8272\uFF08svg fill=currentColor \u5168\u94FE\u7EE7\u627F\uFF09 */
body.fnos-series-panel ${SERIES_BTNROW} span{ color:rgba(255,255,255,.78) !important; }
body.fnos-series-panel ${SERIES_BTNROW} svg{ color:rgba(255,255,255,.92) !important; }
/* \u5706\u5F62\u6309\u94AE\uFF08\u6536\u85CF/\u5DF2\u770B/\u66F4\u591A\uFF09\uFF1A\u534A\u900F\u73BB\u7483\u3001\u65E0\u8FB9\u6846\uFF08\u539F\u751F border+fill-0 \u5B9E\u5FC3\u5E95\u4E00\u5E76\u53BB\u6389\uFF09 */
body.fnos-series-panel ${SERIES_BTNROW} div[class*="size-[54px]"]{
  background:rgba(255,255,255,.10) !important;
  backdrop-filter:blur(20px) saturate(150%) !important;
  -webkit-backdrop-filter:blur(20px) saturate(150%) !important;
  border:none !important;
}
body.fnos-series-panel ${SERIES_BTNROW} div[class*="size-[54px]"]:hover{
  background:rgba(255,255,255,.18) !important;
}
/* N5. \u4FE1\u606F\u9762\u677F\uFF1A\u534A\u900F\u67D4\u5149\u73BB\u7483\uFF0C\u65E0\u8FB9\u6846\u3002
   [lc-1010] \u4E8C\u8F6E\u964D\u5E95\u8272\uFF1Atint .32\u2192.16\u3001blur 40\u219230\u3002
   [lc-1021] \u7528\u6237\u7B2C\u4E09\u8F6E\u53CD\u9988\u300C\u6574\u4E2A\u5DE6\u4E0B\u9762\u677F\u900F\u660E\u518D\u900F\u4E00\u70B9\u300D\uFF1Atint .16\u2192.09\u3001\u767D\u8272\u9AD8\u5149\u68AF\u5EA6\u518D\u964D\u3001
   blur 30\u219226\u3001brightness .78\u2192.86\uFF08\u538B\u6697\u51CF\u8F7B=\u66F4\u900F\uFF0C\u53EF\u8BFB\u6027\u4ECD\u7531 blur+saturate+\u6D45\u8272\u6587\u5B57\u6295\u5F71\u627F\u62C5\uFF09\u3002
   \u65E0\u5361\u65F6 600px\uFF08\u6B63\u597D\u5305\u4F4F\u5DE6\u5217\uFF09\uFF0C\u6709\u5361\u65F6 1020px\uFF08:has \u95E8\u63A7\uFF0C\u5361\u6302\u8F7D/\u64A4\u9664\u81EA\u52A8\u5207\u6362\uFF09\u3002 */
body.fnos-series-panel ${SERIES_PANEL}{
  position:absolute !important;
  bottom:18px !important; left:26px !important;
  width:min(600px, calc(100vw - 52px)) !important;
  max-height:calc(100vh - 32px - 210px) !important;
  padding:18px 20px !important;
  display:block !important;
  background:linear-gradient(160deg,
    rgba(255,255,255,.05) 0%,
    rgba(255,255,255,.014) 45%,
    rgba(255,255,255,.005) 100%),
    rgba(var(--fnos-hero-tint, 25,25,26), .09) !important;
  /* brightness \u538B\u6697\u73BB\u7483\u540E\u7684\u753B\u9762\u800C\u4E0D\u662F\u53E0\u4E0D\u900F\u660E\u8272\uFF08Apple dark vibrancy \u624B\u6CD5\uFF09\u2014\u2014
     \u6D77\u62A5\u7ED3\u6784\u900F\u73BB\u7483\u53EF\u89C1\uFF0C\u767D\u5B57\u5728\u4EAE\u90E8\u6D77\u62A5\u4E0A\u4ECD\u6709\u5BF9\u6BD4\uFF08\u7528\u6237\u8981\u6C42\u534A\u900F\u89C1\u5E95\uFF0C\u7981\u518D\u52A0 tint\uFF09 */
  backdrop-filter:blur(26px) saturate(155%) brightness(.86) !important;
  -webkit-backdrop-filter:blur(26px) saturate(155%) brightness(.86) !important;
  border:none !important;
  box-shadow:0 18px 54px rgba(0,0,0,.32) !important;
  border-radius:22px !important;
  box-sizing:border-box !important;
  overflow:hidden !important;
  z-index:2 !important;
  animation:fnos-series-panel-in .5s cubic-bezier(.22,.61,.36,1) both;
}
body.fnos-series-panel ${SERIES_PANEL}:has(> .fnos-beautify-card){
  width:min(1020px, calc(100vw - 52px)) !important;
}
@keyframes fnos-series-panel-in{
  from{ opacity:0; transform:translateY(14px); }
  to{ opacity:1; transform:none; }
}
/* \u9762\u677F\u5185\u6052\u6697\u6750\u8D28 \u2192 Semi \u6587\u672C\u53D8\u91CF\u91CD\u5B9A\u4E49\u4E3A\u6D45\u8272\uFF08I \u6BB5\u5361\u6837\u5F0F\u96F6\u6539\u52A8\u81EA\u52A8\u8DDF\u968F\uFF09 */
body.fnos-series-panel ${SERIES_PANEL}{
  --semi-color-text-0:rgba(255,255,255,.94);
  --semi-color-text-1:rgba(255,255,255,.72);
  --semi-color-text-2:rgba(255,255,255,.58);
  --semi-color-text-3:rgba(255,255,255,.42);
}
/* N6. \u7B80\u4ECB\uFF1A\u5168\u6587\u5C55\u793A\uFF08tmdbCard.ts \u4ECE React fiber props.intro \u56DE\u586B\uFF0C\u539F\u751F\u88AB\u622A\u6210 1 \u884C\u4E14\u300C\u66F4\u591A\u300D\u70B9\u51FB\u65E0\u6548\uFF09\u3002
   \u56DE\u586B\u6210\u529F\u540E\u6253 .fnos-intro-full \u6807\u8BB0\u9690\u85CF\u300C\u66F4\u591A\u300D\uFF08\u5168\u6587\u5DF2\u793A\uFF0C\u6309\u94AE\u65E0\u529F\u80FD\u4E14 native \u70B9\u51FB\u4E0D\u5C55\u5F00\uFF09\u3002
   \u26A0 \u4E0D\u80FD innerHTML \u6574\u4F53\u66FF\u6362\uFF1A\u90A3\u662F React \u7BA1\u7406\u7684\u5B50\u6811\uFF0C\u66FF\u6362\u540E React \u5378\u8F7D\u65F6 removeChild \u4F1A\u70B8\uFF1B
   \u53EA\u6539\u6587\u672C\u8282\u70B9 data\uFF08\u622A\u65AD\u5E93\u540C\u6B3E\u624B\u6CD5\uFF09\uFF0C\u5E93\u5728 resize \u65F6\u4F1A\u6309\u5B83\u95ED\u5305\u91CC\u7684\u5168\u6587\u91CD\u65B0\u622A\u65AD \u2192
   tmdbCard.ts \u7684 resize \u76D1\u542C\u91CC\u91CD\u8DD1\u56DE\u586B\uFF08220ms \u53BB\u6296\uFF0C\u665A\u4E8E\u5E93\u7684\u540C\u6B65 handler\uFF0C\u6700\u7EC8\u6001\u5FC5\u662F\u6211\u4EEC\uFF09\u3002 */
body.fnos-series-panel ${SERIES_PANEL} > div[class*="text-justify"]{
  margin:0 !important; width:100% !important;
  font-size:14px !important; line-height:1.7 !important;
  color:rgba(255,255,255,.88) !important;
  text-shadow:0 1px 8px rgba(0,0,0,.38) !important;
}
body.fnos-series-panel ${SERIES_PANEL}:has(> .fnos-beautify-card) > div[class*="text-justify"]{
  width:calc(57% - 15px) !important;
}
body.fnos-series-panel .fnos-intro-full [class*="ml-1"][class*="cursor-pointer"]{
  display:none !important;
}
/* N7. \u5B63\u9009\u62E9\uFF1AApple TV \u5F0F\u6A2A\u6ED1\u884C\u3002[lc-1021] \u7528\u6237\u5B9A\u7A3F\uFF1A\u6D77\u62A5\u4FDD\u6301**\u539F\u751F\u7AD6\u7248 2:3**\uFF08\u64A4\u9500 lc-1010 \u7684
   16:9 \u6A2A\u7248\u5F3A\u8F6C\u2014\u2014\u5B9E\u673A\u53D1\u73B0\u5F3A\u8F6C\u540E\u5B63\u884C\u53F3\u4FA7\u51FA\u73B0\u9ED1\u5757\uFF0C\u4E14\u6A2A\u7248\u4E22\u6389\u4E86\u6D77\u62A5\u539F\u753B\u7684\u7AD6\u7248\u6784\u56FE\uFF09\uFF1B
   \u591A\u5B63\u5E03\u5C40 = \u5361\u5BBD 25%-11px\uFF08600/1020 \u4E24\u79CD\u9762\u677F\u5BBD\u4E0B\u90FD\u6070\u597D 4 \u5F20\u6574\u5361\u4E00\u5C4F\uFF0C\u4E0D\u51FA\u73B0\u88C1\u8FB9\u788E\u7247\uFF09\uFF0C
   \u8D85\u51FA\u6A2A\u5411\u6ED1\u52A8\uFF08\u6EDA\u52A8\u6761\u9690\u85CF\uFF09\u3002
   \u5B63\u5361 = .card-root\uFF1Amainwin.ts \u2469 \u4F1A\u7ED9\u5B83\u73BB\u7483\u5361\u5B9E\u5FC3\u5E95+\u8FB9\u6846 \u2192 \u5728\u9762\u677F\u5185\u5168\u90E8\u53BB\u6846\u53BB\u5B9E\u5FC3\uFF08\u7528\u6237\u70B9\u540D\uFF09\u3002
   \u26A0 \u9ED1\u8FB9\u771F\u51F6\uFF08lc-1021 \u6D3B\u4F53 CDP \u5B9E\u8BC1\uFF0CNAS CSS \u539F\u6587\uFF09\uFF1A
     .card-root{width:var(--card-width)}
     .card-root .poster-box{--poster-box-width:var(--card-width);
       aspect-ratio:var(--poster-aspect-ratio,2/3); width:var(--poster-box-width);
       border:1px solid var(--semi-color-card-border); border-radius:8px; overflow:hidden}
   \u6D77\u62A5\u5BBD\u5EA6\u662F**\u53D8\u91CF\u9489\u6B7B**\u7684\uFF08\u4E0D\u8DDF\u968F\u5361\u7247\u5B9E\u9645\u5BBD\u5EA6\uFF09\uFF1Alc-1010 \u628A\u5361\u5F3A\u6491 238px \u65F6\u6D77\u62A5\u505C\u5728 ~162px
   \u2192 \u53F3\u4FA7 76px \u7A7A\u5E26\u9732\u51FA\u6DF1\u8272\u6E10\u53D8/\u5E95\u56FE = \u7528\u6237\u622A\u56FE\u7684\u9ED1\u8FB9\uFF1B\u53CD\u8FC7\u6765\u5361\u6536\u7A84\u540E\u6D77\u62A5\u4F1A\u6EA2\u51FA\u538B\u5230\u90BB\u5361\u3002
   \u2234 \u5FC5\u987B\u628A poster-box \u5BBD\u5EA6\u6539\u56DE 100% \u8DDF\u968F\u5361\u7247\uFF0C\u539F\u751F 1px \u63CF\u8FB9\u4E0E\u300C\u65E0\u7EBF\u6761\u300D\u73BB\u7483\u4E00\u5E76\u53BB\u6846\u3002 */
body.fnos-series-panel ${SERIES_PANEL} > div[class*="flex-wrap"]{
  margin:14px 0 0 !important; width:100% !important;
  display:flex !important; flex-wrap:nowrap !important;
  overflow-x:auto !important; overflow-y:hidden !important;
  gap:14px !important; padding:2px !important;
  scrollbar-width:none !important;
}
body.fnos-series-panel ${SERIES_PANEL} > div[class*="flex-wrap"]::-webkit-scrollbar{ display:none !important; }
body.fnos-series-panel ${SERIES_PANEL}:has(> .fnos-beautify-card) > div[class*="flex-wrap"]{
  width:calc(57% - 15px) !important;
}
body.fnos-series-panel ${SERIES_PANEL} > div[class*="flex-wrap"] > [data-id="details"]{
  width:calc(25% - 11px) !important; flex:0 0 auto !important;
  background:transparent !important; border:none !important; box-shadow:none !important;
  backdrop-filter:none !important; -webkit-backdrop-filter:none !important;
}
/* \u6D77\u62A5\u7AD6\u7248 2:3\uFF08\u539F\u751F\u6BD4\u4F8B\uFF09+ \u5BBD\u5EA6\u8DDF\u968F\u5361\u7247\uFF08\u6390\u6389\u9ED1\u8FB9\u6839\u6E90\uFF0C\u89C1 N7 \u5934\u6CE8\uFF09+ \u53BB\u539F\u751F 1px \u63CF\u8FB9\uFF1A
   \u5BB9\u5668\u7ED9\u6BD4\u4F8B\u4E0E\u5BBD\u5EA6\u3001\u5185\u90E8 absolute \u586B\u6EE1\u94FE\u4E0D\u52A8\uFF08\u540C lc-986 \u7ED3\u8BBA\uFF09 */
body.fnos-series-panel ${SERIES_PANEL} > div[class*="flex-wrap"] .poster-box{
  width:100% !important;
  aspect-ratio:2 / 3 !important;
  border:none !important;
}
/* [lc-1021] \u5B63\u5361\u5185\u5C42\u9632\u9ED1\u5757\u4FDD\u9669\uFF1A\u539F\u751F\u6D77\u62A5\u5BB9\u5668/\u5360\u4F4D\u5C42\u7684\u6DF1\u8272\u5E95\uFF08--semi-color-bg-placeholder\uFF09
   \u5728\u73BB\u7483\u4E0A\u4E00\u5F8B\u900F\u660E\u5316/\u5F31\u5316 \u2014\u2014 \u56FE\u7247\u52A0\u8F7D\u671F\u95F4\u73BB\u7483\u4E0A\u4E0D\u518D\u95EA\u6DF1\u8272\u5757 */
body.fnos-series-panel ${SERIES_PANEL} > div[class*="flex-wrap"] [data-id="details"] .poster-box,
body.fnos-series-panel ${SERIES_PANEL} > div[class*="flex-wrap"] [data-id="details"] > div:first-child{
  background:transparent !important;
}
body.fnos-series-panel ${SERIES_PANEL} > div[class*="flex-wrap"] [data-id="details"] [class*="bg-[var(--semi-color-bg-placeholder)]"]{
  background:rgba(255,255,255,.06) !important;
}
/* \u5E95\u90E8\u6E10\u53D8\u5C42\uFF1A\u7AD6\u7248 198px \u9AD8\u7ED9 64px\uFF08\u539F 76px \u4E3A 2:3 \u8BBE\u8BA1\uFF0C\u4EC5\u5FAE\u8C03\uFF09 */
body.fnos-series-panel ${SERIES_PANEL} > div[class*="flex-wrap"] [data-id="details"] > div:first-child [class*="bg-gradient-to-t"]{
  height:64px !important;
}
body.fnos-series-panel ${SERIES_PANEL} > div[class*="flex-wrap"] [data-id="details"] p{
  text-align:left !important; margin:6px 0 0 1px !important;
  font-size:12px !important;
  color:rgba(255,255,255,.9) !important;
}
/* \u6807\u9898/\u526F\u9898\u6587\u672C\u5757\u662F a.flex.flex-col.items-center \u2192 flex \u5C45\u4E2D\u538B\u8FC7 text-align\uFF0C\u6539\u5BB9\u5668\u5BF9\u9F50 */
body.fnos-series-panel ${SERIES_PANEL} > div[class*="flex-wrap"] [data-id="details"] > a[class*="items-center"]{
  align-items:flex-start !important;
}
body.fnos-series-panel ${SERIES_PANEL} > div[class*="flex-wrap"] [data-id="details"] p + p{
  margin:2px 0 0 1px !important;
  font-size:11px !important;
  color:rgba(255,255,255,.55) !important;
}
/* J \u6BB5\u4F1A\u7ED9\u5B63\u5361\u6807\u9898\u8FFD\u52A0\u6E05\u6670\u5EA6\u80F6\u56CA\uFF08\u5B63\u5361\u540C\u6837\u5E26 data-id=details + \u89D2\u6807\u4F4D\u56FE\uFF0C\u590D\u7528\u96C6\u5361\u903B\u8F91\uFF09\uFF1A
   \u539F\u751F\u6807\u9898 p \u82E5\u5E26 truncate \u4F1A\u628A\u80F6\u56CA\u88C1\u6CA1 \u2192 \u540C J \u6BB5\u7684\u89E3\u7981\u89C4\u5219\uFF0C\u6B64\u5904\u6309\u9762\u677F\u4F5C\u7528\u57DF\u91CD\u5199 */
body.fnos-series-panel ${SERIES_PANEL} [data-id="details"] p:has(> .fnos-ep-res){
  white-space:normal !important; overflow:visible !important; text-overflow:clip !important;
}
/* N8. \u539F\u751F\u5916\u94FE\u884C\uFF08\u94FE\u63A5\uFF1AIMDB\u94FE\u63A5\uFF09\u9690\u85CF \u2014\u2014 \u4E0E\u5B63\u9875 A \u6BB5\u540C\u4E00\u51B3\u7B56\uFF08lc-988 \u7528\u6237\u660E\u786E\u8981\u6C42\u53BB\u6389\uFF09\uFF0C
   \u5361\u5185 N8b \u5916\u94FE\u533A\u5DF2\u8986\u76D6\uFF1B\u53CC\u6761\u4EF6\u540C A \u6BB5\uFF08\u6709\u5916\u94FE \u4E14 \u65E0\u4EBA\u7269\u94FE\u63A5\uFF09\u3002 */
body.fnos-series-panel ${SERIES_PANEL} > div[class*="flex flex-col gap-4"]:has(a[href*="imdb.com"], a[href*="themoviedb.org"]):not(:has(a[href*="/v/person/"])){
  display:none !important;
}
/* N8b. TMDB \u5361\uFF1A\u7EDD\u5BF9\u5B9A\u4F4D\u5230\u53F3\u5217\uFF08\u9762\u677F\u9AD8\u5EA6\u53EA\u7531\u5DE6\u5217\u7B80\u4ECB+\u5B63\u9009\u9A71\u52A8\uFF0C\u5361\u8D85\u9AD8\u65F6\u5185\u90E8\u6EDA\u52A8\uFF0C
   \u4E0D\u4F1A\u50CF grid \u6D41\u5185\u5B50\u9879\u90A3\u6837\u628A\u6574\u9762\u677F\u6491\u5230 max-height\uFF09\u3002\u5361\u81EA\u8EAB\u65E0\u6846\u65E0\u5E95 \u2014\u2014 \u73BB\u7483\u5C31\u662F\u5BB9\u5668\uFF08\u7528\u6237\u70B9\u540D\uFF09\u3002
   \u5206\u8282\u53D1\u4E1D\u7EBF\u5728\u672C\u9875\u53BB\u9664\uFF1A\u73BB\u7483\u4E0A\u4E0D\u518D\u53E0\u7EBF\u6761\u3002
   \u26A0 [lc-1037] \u4E91\u6BCD\u5F00\u542F\u65F6\u672C\u6761 transparent \u4ECD\u80FD\u751F\u6548\u7684\u524D\u63D0\uFF1AtmdbCard \u5728\u4E00\u7EA7\u9875\u7ED9\u5361\u6253\u4E86
   data-fntv-glass-exclude\u2014\u2014\u5426\u5219 glassUI \u2461 [class*="card"] \u78E8\u7802\u5E95 (0,6,1) \u538B\u8FC7\u672C\u6761 (0,3,2)\uFF0C
   \u5361\u88AB\u6253\u56DE\u78E8\u7802\u767D\uFF08\u7528\u6237\u62A5\u969C\u300C\u767D\u70B9\u663E\u793A\u4E0D\u7A33\u5B9A\u300D\u7684\u6839\u56E0\uFF09\u3002\u5220\u90A3\u884C attr \u672C\u6761\u5728\u4E91\u6BCD\u4E0B\u5373\u5931\u6548\u3002 */
body.fnos-series-panel ${SERIES_PANEL} > .fnos-beautify-card{
  position:absolute !important;
  top:16px !important; bottom:16px !important;
  left:calc(57% + 6px) !important; right:16px !important;
  width:auto !important;
  margin:0 !important; padding:2px 10px 2px 4px !important;
  background:transparent !important; border:none !important; box-shadow:none !important;
  overflow-y:auto !important; overflow-x:hidden !important;
  scrollbar-width:thin !important;
  scrollbar-color:rgba(255,255,255,.16) transparent !important;
}
body.fnos-series-panel ${SERIES_PANEL} > .fnos-beautify-card::-webkit-scrollbar{ width:4px !important; }
body.fnos-series-panel ${SERIES_PANEL} > .fnos-beautify-card::-webkit-scrollbar-thumb{
  background:rgba(255,255,255,.16) !important; border-radius:2px !important;
}
body.fnos-series-panel ${SERIES_PANEL} .fnos-showinfo__sec{
  border-top:none !important; padding-top:12px !important;
}

/* ===== O. Movie \u4E00\u7EA7\u9875\uFF1A\u6EE1\u5C4F\u6D77\u62A5 + \u5DE6\u4E0B\u67D4\u5149\u73BB\u7483\u805A\u7C07 + TMDB \u7535\u5F71\u5361\uFF08lc-1028\uFF09=====
   \u8BC9\u6C42\uFF08\u7528\u6237\uFF09\uFF1A\u300C\u5267\u96C6\u7684\u4E00\u7EA7\u548C\u4E8C\u7EA7\u8BE6\u60C5\u9875\u90FD\u4F18\u5316\u597D\u4E86\uFF0C\u4F46\u662F\u7535\u5F71\u7684\u8BE6\u60C5\u9875\u6CA1\u6709\u4F18\u5316\uFF0C\u7535\u5F71\u53EA\u8981\u4E00\u4E2A
   \u8BE6\u60C5\u9875\u300D\u3002\u63A2\u67E5\u7ED3\u8BBA\uFF08dest/_verify/lc1028-explore/ \u6D3B\u4F53\u5B9E\u91C7\uFF09\uFF1A\u7535\u5F71\u9875\u4E0E Series \u4E00\u7EA7\u9875\u540C\u65CF\u540C\u6784
   \uFF08\u540C col/wrapper/hero \u7C7B\u540D/.gradient/logo \u951A\u70B9/mt-4 \u6309\u94AE\u884C\uFF09\uFF0C\u5DEE\u5F02\u4EC5\u5728 col.children[1..3]
   = \u7B80\u4ECB(px-[46px]) / \u6F14\u804C\u4EBA\u5458(mb-10) / \u6587\u4EF6\u4FE1\u606F+IMDB(px-[46px] gap-4)\u3002
   \u672C\u6BB5\u955C\u50CF N \u6BB5\u7684\u8BBE\u8BA1\u8BED\u8A00\uFF08\u7528\u6237\u5DF2\u5B9A\u7A3F\uFF09\uFF0C\u5DEE\u5F02\u70B9\uFF1A
   \xB7 \u9762\u677F = \u7B80\u4ECB\u5BB9\u5668\uFF08O5\uFF09\uFF0C\u805A\u7C07\u91CC\u6CA1\u6709\u5B63\u9009 \u2192 \u9762\u677F\u9AD8\u5EA6\u53EA\u5269\u7B80\u4ECB\u9A71\u52A8\uFF08--fnos-cluster-h \u540C\u540D\u590D\u7528\uFF09\uFF1B
   \xB7 \u6309\u94AE\u884C\u542B\u8FDB\u5EA6\u6761 + \u53CC\u884C meta\uFF08\u5E74\u4EFD/\u7247\u957F/\u7C7B\u578B/\u5730\u533A/\u5FBD\u7AE0/\u6765\u6E90 + \u5B57\u5E55/\u97F3\u8F68\u9009\u62E9\u5668\uFF09\uFF0C\u9AD8\u4E8E Series
     \u7684\u5355\u884C\u6309\u94AE \u2192 logo \u4E0A\u79FB\u91CF +20px\uFF08O3 \u7528 +120px\uFF09\uFF1B
   \xB7 fiber \u5168\u6587\u5B57\u6BB5\u662F overview \u4E0D\u662F intro\uFF08tmdbCard._fillSeriesIntro \u53CC\u952E\u515C\u5E95\uFF09\uFF1B
   \xB7 \u6F14\u804C\u4EBA\u5458/\u6587\u4EF6\u4FE1\u606F/\u89C6\u9891\u4FE1\u606F\u4FDD\u7559\u5728\u9996\u5C4F\u6298\u53E0\u7EBF\u4EE5\u4E0B\u81EA\u7136\u6EDA\u52A8\uFF08\u7535\u5F71\u72EC\u6709\u6570\u636E\uFF0C\u4E0D\u9690\u85CF\uFF09\uFF1B
   \xB7 K/L/M/\u80CC\u666F\u900F\u660E\u5316\u56E0 hero/\u9876\u680F\u7C7B\u540D\u540C\u65CF\u65E9\u5DF2\u8986\u76D6\u672C\u9875\uFF0C\u672C\u6BB5\u53EA\u8865\u5E03\u5C40\u4E0E\u805A\u7C07\u3002
   \u95E8\u63A7 = body.fnos-movie-panel\uFF08tmdbCard._armSeriesPanel \u6309\u8DEF\u7531\u6253\uFF0CMovie \u9875\u4E0D\u518D\u5403 N \u6BB5\uFF09\u3002 */
/* O1. col \u6EE1\u5C4F\u5BB9\u5668\uFF08\u540C N1\uFF09 */
body.fnos-movie-panel ${MOVIE_COL}{
  position:relative !important;
  min-height:calc(100vh - 32px) !important;
  margin-bottom:0 !important;
}
/* O2. hero \u6EE1\u5C4F + \u4E0A\u63D0\u5403\u6389 32px \u6807\u9898\u680F\uFF08\u76F4\u63A5\u91C7\u7528 N2+lc-1024 \u7684\u6700\u7EC8\u5F62\u6001\uFF0C\u7528\u6237\u5DF2\u9A8C\u6536\uFF09 */
body.fnos-movie-panel .trim-mc__details--key-version{
  height:100vh !important;
  min-height:0 !important; max-height:none !important;
  margin-top:-32px !important;
}
/* \u5E95\u90E8\u6E10\u53D8\u906E\u7F69\u91CD\u505A\uFF08\u540C N2\uFF1A25deg \u5BF9\u89D2\u6E10\u9690\uFF0C\u53EA\u62A4\u5DE6\u4E0B\u805A\u7C07\u6587\u5B57\u533A\uFF1B\u53CC\u7C7B\u540D\u6253\u5E73 L \u6BB5\u540C\u9009\u62E9\u5668\uFF09 */
body.fnos-movie-panel .trim-mc__details--key-version.trim-mc__details--key-version .gradient{
  height:58% !important;
  background-image:linear-gradient(25deg,
    rgba(var(--fnos-hero-tint, 25,25,26), .62) 0%,
    rgba(var(--fnos-hero-tint, 25,25,26), .34) 30%,
    rgba(var(--fnos-hero-tint, 25,25,26), .10) 55%,
    rgba(var(--fnos-hero-tint, 25,25,26), 0) 75%) !important;
}
/* O2b. \u9876\u680F\u5168\u900F\uFF08\u540C N2b\uFF1AL \u6BB5\u73BB\u7483\u6761\u5728\u6EE1\u5C4F\u6D77\u62A5\u4E0A\u8BFB\u4F5C\u6697\u5E26\uFF1B\u56FE\u6807 K \u6BB5\u767D\u8272 + drop-shadow\uFF09 */
body.fnos-movie-panel div[class*="h-[80px]"][class*="top-0"]::before{
  content:none !important;
}
body.fnos-movie-panel div[class*="h-[80px]"][class*="top-0"] svg{
  filter:drop-shadow(0 1px 6px rgba(0,0,0,.4));
}
/* O2c. \u6807\u9898\u680F\u6458\u6761\u9650\u5B9A**\u975E\u73BB\u7483\u6A21\u5F0F**\uFF08\u540C N2c [lc-1030]\uFF1B\u73BB\u7483\u6A21\u5F0F\u8D70 P1 \u78E8\u7802\u53D6\u8272\u6761\uFF09 */
html:not([data-fntv-glass]) body.fnos-movie-panel #custom-titlebar[data-fntv-tb]::before{
  content:none !important;
}
body.fnos-movie-panel #custom-titlebar[data-fntv-tb] button svg{
  filter:drop-shadow(0 1px 6px rgba(0,0,0,.4));
}
/* O3. logo \u4E0A\u79FB\uFF08\u540C N3\uFF1B+120px\uFF1A\u7535\u5F71\u6309\u94AE\u884C\u542B\u8FDB\u5EA6\u6761+\u53CC\u884C meta\uFF0C\u6BD4 Series \u5355\u884C\u9AD8 ~20px\uFF09 */
body.fnos-movie-panel .trim-mc__details--key-version > [class*="inset-x-[46px]"][class*="bottom-[30px]"]{
  bottom:calc(var(--fnos-cluster-h, 360px) + 120px) !important;
}
/* O4. \u6309\u94AE\u884C\u60AC\u6D6E\uFF08\u540C N4\uFF1BMOVIE_BTNROW \u4E0E SERIES_BTNROW \u540C\u6784\uFF0C\u8FDB\u5EA6\u6761/meta \u884C\u968F\u884C\u4E00\u8D77\u60AC\u6D6E\uFF09*/
body.fnos-movie-panel ${MOVIE_BTNROW}{
  position:absolute !important;
  bottom:calc(var(--fnos-cluster-h, 360px) + 16px) !important;
  left:26px !important;
  width:min(1020px, calc(100vw - 52px)) !important;
  padding:0 20px !important; margin:0 !important;
  box-sizing:border-box !important; z-index:3 !important;
}
/* \u6309\u94AE/\u6587\u5B57/\u56FE\u6807\u6D45\u8272\u5316\uFF08\u7535\u5F71\u9875 meta \u8D70 div \u800C\u975E span\uFF0C\u9700\u8865 div/divider \u4E24\u7C7B\uFF09 */
body.fnos-movie-panel ${MOVIE_BTNROW} span{
  color:rgba(255,255,255,.78) !important;
  text-shadow:0 1px 2px rgba(0,0,0,.6), 0 2px 18px rgba(0,0,0,.5) !important;
}
body.fnos-movie-panel ${MOVIE_BTNROW} svg{ color:rgba(255,255,255,.92) !important; }
body.fnos-movie-panel ${MOVIE_BTNROW} div[class*="text-[var(--semi-color-text"]{ color:rgba(255,255,255,.78) !important; }
body.fnos-movie-panel ${MOVIE_BTNROW} div[class*="text-[var(--semi-color-divider"]{ color:rgba(255,255,255,.35) !important; }
body.fnos-movie-panel ${MOVIE_BTNROW} img{ filter:drop-shadow(0 1px 4px rgba(0,0,0,.45)); }
/* \u5706\u5F62\u6309\u94AE\uFF08\u6536\u85CF/\u5DF2\u770B/\u66F4\u591A\uFF09\uFF1A\u534A\u900F\u73BB\u7483\u3001\u65E0\u8FB9\u6846\uFF08\u539F\u751F border+fill-0 \u5B9E\u5FC3\u5E95\u4E00\u5E76\u53BB\u6389\uFF09 */
body.fnos-movie-panel ${MOVIE_BTNROW} div[class*="size-[54px]"]{
  background:rgba(255,255,255,.10) !important;
  backdrop-filter:blur(20px) saturate(150%) !important;
  -webkit-backdrop-filter:blur(20px) saturate(150%) !important;
  border:none !important;
}
body.fnos-movie-panel ${MOVIE_BTNROW} div[class*="size-[54px]"]:hover{
  background:rgba(255,255,255,.18) !important;
}
/* O5. \u7B80\u4ECB\u9762\u677F\uFF1A\u534A\u900F\u67D4\u5149\u73BB\u7483\uFF08\u53C2\u6570=N5 \u7528\u6237\u4E09\u8F6E\u5B9A\u7A3F\u503C\uFF1Atint .09/blur 26/brightness .86\uFF09
   \u65E0\u5361 600px\uFF1B\u6709\u5361 1020px\uFF08:has \u95E8\u63A7\uFF09\u3002\u26A0 \u6574\u4E32\u7CBE\u786E\u7C7B\u540D\uFF08\u65E0 gap-4\uFF09\u4E0E\u6587\u4EF6\u4FE1\u606F\u533A\u533A\u5206\u3002 */
body.fnos-movie-panel ${MOVIE_PANEL}{
  position:absolute !important;
  /* [lc-1031] min-height \u8BA9 TMDB \u5361(absolute, top/bottom:16)\u4E0D\u518D\u88AB\u7B80\u77ED\u7B80\u4ECB\u9501\u6210\u77EE\u6761\uFF1A
     \u7535\u5F71\u7B80\u4ECB\u5E38\u53EA\u6709\u4E00\u4E24\u884C\uFF0C\u9762\u677F\u968F\u4E4B\u53EA\u5269 ~150px\uFF0C\u5361\u5185\u5BB9\u88AB\u88C1\u5F97\u53EA\u5269\u8BC4\u5206+meta\u3002 */
  min-height:320px !important;
  /* [lc-1028] top \u951A\u5B9A\u800C\u975E bottom\uFF1ASeries \u9875\u9762\u677F\u662F col \u672B\u5B50\u8282\u70B9\uFF08bottom:18=\u8D34\u9996\u5C4F\u5E95\uFF09\uFF0C
     \u7535\u5F71\u9875 col \u5728\u9762\u677F\u4E4B\u540E\u8FD8\u6709\u6F14\u804C\u4EBA\u5458/\u6587\u4EF6\u4FE1\u606F\uFF08\u6298\u53E0\u7EBF\u4E0B\u5EF6\u4F38\uFF09\uFF0Ccol \u5E95\u8FDC\u5728\u89C6\u53E3\u5916\u2014\u2014
     bottom \u4F1A\u628A\u9762\u677F\u951A\u5230\u89C6\u7A97\u5916\uFF08\u9996\u7248\u771F\u673A\u622A\u753B\u9762\u677F\u6D88\u5931\u7684\u6839\u56E0\uFF09\u3002top = 100vh - 32(body
     \u9876padding, \u5217\u9876\u968F\u4E4B\u4E0B\u79FB) - cluster-h\uFF08cluster-h=\u9762\u677F\u9AD8+18\uFF0CJS \u5B9E\u6D4B\u56DE\u586B\uFF09\u6070\u4F7F\u9762\u677F
     \u5E95\u6CBF\u8D34\u5728\u9996\u5C4F\u5E95\u6CBF\u4E0A\u65B9 18px\uFF0C\u4E0E\u5217\u9AD8\u89E3\u8026\uFF08\u6D3B\u4F53 geom.cjs\uFF1A-32 \u524D\u5E95\u6CBF 1014\uFF0C\u540E 982\uFF09\u3002 */
  top:calc(100vh - 32px - var(--fnos-cluster-h, 360px)) !important; left:26px !important;
  width:min(600px, calc(100vw - 52px)) !important;
  max-height:calc(100vh - 32px - 230px) !important;
  padding:18px 20px !important;
  display:block !important;
  background:linear-gradient(160deg,
    rgba(255,255,255,.05) 0%,
    rgba(255,255,255,.014) 45%,
    rgba(255,255,255,.005) 100%),
    rgba(var(--fnos-hero-tint, 25,25,26), .09) !important;
  backdrop-filter:blur(26px) saturate(155%) brightness(.86) !important;
  -webkit-backdrop-filter:blur(26px) saturate(155%) brightness(.86) !important;
  border:none !important;
  box-shadow:0 18px 54px rgba(0,0,0,.32) !important;
  border-radius:22px !important;
  box-sizing:border-box !important;
  overflow:hidden !important;
  z-index:2 !important;
  animation:fnos-series-panel-in .5s cubic-bezier(.22,.61,.36,1) both;
}
body.fnos-movie-panel ${MOVIE_PANEL}:has(> .fnos-beautify-card){
  width:min(1020px, calc(100vw - 52px)) !important;
}
/* \u9762\u677F\u5185\u6052\u6697\u6750\u8D28 \u2192 Semi \u6587\u672C\u53D8\u91CF\u91CD\u5B9A\u4E49\u4E3A\u6D45\u8272\uFF08I \u6BB5\u5361\u6837\u5F0F\u96F6\u6539\u52A8\u81EA\u52A8\u8DDF\u968F\uFF09 */
body.fnos-movie-panel ${MOVIE_PANEL}{
  --semi-color-text-0:rgba(255,255,255,.94);
  --semi-color-text-1:rgba(255,255,255,.72);
  --semi-color-text-2:rgba(255,255,255,.58);
  --semi-color-text-3:rgba(255,255,255,.42);
}
/* O6. \u7B80\u4ECB\uFF1A\u5168\u6587\u5C55\u793A\uFF08tmdbCard \u56DE\u586B fiber props.overview\uFF0C\u539F\u751F\u622A\u65AD+\u300C\u66F4\u591A\u300D\u540C\u6B3E\u5931\u6548\uFF09+ \u9690\u85CF\u300C\u66F4\u591A\u300D */
body.fnos-movie-panel ${MOVIE_PANEL} > div[class*="text-justify"]{
  margin:0 !important; width:100% !important;
  font-size:14px !important; line-height:1.7 !important;
  color:rgba(255,255,255,.88) !important;
  text-shadow:0 1px 8px rgba(0,0,0,.38) !important;
}
body.fnos-movie-panel ${MOVIE_PANEL}:has(> .fnos-beautify-card) > div[class*="text-justify"]{
  width:calc(57% - 15px) !important;
}
body.fnos-movie-panel .fnos-intro-full [class*="ml-1"][class*="cursor-pointer"]{
  display:none !important;
}
/* O8b. TMDB \u7535\u5F71\u5361\uFF1A\u7EDD\u5BF9\u5B9A\u4F4D\u5230\u9762\u677F\u53F3\u5217\uFF08\u540C N8b\uFF1B\u5185\u90E8\u6EDA\u52A8\u4E0D\u6491\u9AD8\u9762\u677F\uFF1B\u5361\u81EA\u8EAB\u65E0\u6846\u65E0\u5E95\uFF09 */
body.fnos-movie-panel ${MOVIE_PANEL} > .fnos-beautify-card{
  position:absolute !important;
  top:16px !important; bottom:16px !important;
  left:calc(57% + 6px) !important; right:16px !important;
  width:auto !important;
  margin:0 !important; padding:2px 10px 2px 4px !important;
  background:transparent !important; border:none !important; box-shadow:none !important;
  overflow-y:auto !important; overflow-x:hidden !important;
  scrollbar-width:thin !important;
  scrollbar-color:rgba(255,255,255,.16) transparent !important;
}
body.fnos-movie-panel ${MOVIE_PANEL} > .fnos-beautify-card::-webkit-scrollbar{ width:4px !important; }
body.fnos-movie-panel ${MOVIE_PANEL} > .fnos-beautify-card::-webkit-scrollbar-thumb{
  background:rgba(255,255,255,.16) !important; border-radius:2px !important;
}
body.fnos-movie-panel ${MOVIE_PANEL} .fnos-showinfo__sec{
  border-top:none !important; padding-top:12px !important;
}
/* O10. \u4E00\u5C4F\u8BED\u4E49\uFF08\u7528\u6237\u6307\u5B9A\u300C\u4E0D\u8981\u6EDA\u52A8\u9875\u9762\u300D\uFF0Clc-1029\uFF09\uFF1A\u6F14\u804C\u4EBA\u5458/\u6587\u4EF6\u4FE1\u606F/\u89C6\u9891\u4FE1\u606F/IMDB \u884C
   \u6574\u4F53\u9690\u85CF\u2014\u2014\u4EBA\u5458\u4FE1\u606F\u7531 TMDB \u7535\u5F71\u5361\u7684\u5BFC\u6F14/\u7F16\u5267/\u4E3B\u6F14\u8986\u76D6\uFF0C\u6587\u4EF6\u7EC6\u8282\uFF08\u8DEF\u5F84/\u5927\u5C0F/\u7F16\u7801\uFF09\u4E0D\u53C2\u4E0E
   \u6D4F\u89C8\u51B3\u7B56\uFF08\u6E05\u6670\u5EA6\u5FBD\u7AE0/\u5B57\u5E55/\u97F3\u8F68\u9009\u62E9\u5668\u5DF2\u5728\u805A\u7C07 meta \u884C\uFF09\u3002col \u53EA\u5269 wrapper(100vh) +
   \u9762\u677F(absolute) \u2192 \u9875\u9762\u65E0\u6EDA\u52A8\uFF0C\u4E0E Series \u4E00\u7EA7\u9875\u540C\u4E00\u5C4F\u8BED\u4E49\u3002
   \u26A0 \u53D6\u4EE3\u9996\u7248 O9\uFF08\u6F14\u5458\u533A\u7CBE\u4FEE\uFF09\uFF1A\u533A\u5DF2\u9690\u85CF\uFF0C\u7CBE\u4FEE\u65E0\u5BF9\u8C61\u3002\u6F14\u804C\u4EBA\u5458\u7D22\u5F15 = col.children[2]
     (nth-child(3))\uFF0C\u6587\u4EF6\u4FE1\u606F\u533A = nth-child(4)\u3002 */
body.fnos-movie-panel ${MOVIE_COL} > :nth-child(3),
body.fnos-movie-panel ${MOVIE_COL} > :nth-child(4){
  display:none !important;
}

/* ===== P. \u4E91\u6BCD\u589E\u5F3A\uFF08Glass UI\uFF09\u8054\u52A8\uFF1A\u73BB\u7483\u6A21\u5F0F\u4E0B\u805A\u7C07/\u6807\u9898\u680F\u6750\u8D28\u7EDF\u4E00\uFF08lc-1030\uFF09=====
   \u7528\u6237\u62A5\u969C\uFF08\u73BB\u7483\u5F00\u542F + \u6D45\u8272\u6D77\u62A5\u622A\u56FE\uFF09\uFF1A\u2460 \u5DE6\u4E0B\u805A\u7C07\u662F\u300C\u6D77\u62A5\u53D6\u8272\u6DF1\u8272\u73BB\u7483\u300D\uFF08heroTint \u6052\u6697
   L<=0.20 + brightness(.86) \u538B\u6697\uFF09\uFF0C\u538B\u5728\u6D45\u8272\u6D77\u62A5\u4E0A\u8BFB\u4F5C\u4E00\u5757\u6697\u8272\u6C61\u6E0D\uFF0C\u4E0E\u5168\u5C4F\u73BB\u7483\u6750\u8D28\u4E0D\u534F\u8C03\uFF1B
   \u2461 \u9876\u680F\u8F6F\u4EF6\u63A7\u5236\u680F\u6A2A\u6761\uFF08N2c/O2c \u6458\u6761\u540E=\u88F8\u6D77\u62A5+\u767D\u7A97\u63A7\u952E\uFF09\u4E0D\u534F\u8C03\uFF0C\u8981\u6C42\u6539\u56DE\u81EA\u52A8\u53D6\u8272\u3002
   \u65B9\u6848\uFF1A\u73BB\u7483\u6A21\u5F0F\u4E0B \u2460 \u805A\u7C07\u6539\u7528**\u73BB\u7483\u8272\u677F\u4E2D\u6027\u78E8\u7802**\uFF08--fntv-glass-tint-* \u968F html.dark \u81EA\u9002\u5E94\uFF1A
   \u6D45\u8272\u4E3B\u9898\u767D\u78E8\u7802/\u6DF1\u8272\u4E3B\u9898\u6DF1\u78E8\u7802\uFF09\uFF0C\u53BB\u6389 brightness \u538B\u6697\uFF0C\u9762\u677F\u6587\u5B57\u968F\u73BB\u7483\u4E3B\u9898\u7FFB\u6DF1/\u7FFB\u767D\uFF1B
   \u2461 \u6807\u9898\u680F\u53D6\u8272\u6761\u56DE\u5F52\u5E76\u78E8\u7802\u5316\uFF08\u534A\u900F\u53D6\u8272 + blur\uFF0C\u6DF1 tint \u4FDD\u767D\u56FE\u6807\u5BF9\u6BD4\u5EA6\uFF0C\u6BDB\u73BB\u7483\u8FB9\u81EA\u7136\u878D\u5165\u6D77\u62A5\uFF09\u3002
   \u975E\u73BB\u7483\u6A21\u5F0F\u4E0D\u5339\u914D\u672C\u6BB5\u4EFB\u4F55\u89C4\u5219 = \u5DF2\u9A8C\u6536\u7684\u53D6\u8272\u73BB\u7483\u539F\u6837\u3002 */
/* P1. \u6807\u9898\u680F\u81EA\u52A8\u53D6\u8272\u6761\u56DE\u5F52\uFF08\u78E8\u7802\u5316\uFF1BM \u6BB5\u5B9E\u5FC3 alpha1 \u5728\u73BB\u7483\u6A21\u5F0F\u4E0B\u88AB\u672C\u6761\u8986\u76D6\u4E3A\u534A\u900F\u78E8\u7802\uFF09 */
html[data-fntv-glass] body.fnos-series-panel #custom-titlebar[data-fntv-tb]::before,
html[data-fntv-glass] body.fnos-movie-panel #custom-titlebar[data-fntv-tb]::before{
  background:rgba(var(--fnos-hero-tint, 25,25,26), .45) !important;
  backdrop-filter:blur(18px) saturate(1.2);
  -webkit-backdrop-filter:blur(18px) saturate(1.2);
}
/* P2. [lc-1031] \u805A\u7C07\u6750\u8D28\u6781\u6027\u8DDF**\u6D77\u62A5\u660E\u6697**\u8D70\uFF08\u4E0D\u8DDF\u4E3B\u9898\u2014\u2014\u9762\u677F\u7684\u5B9E\u9645\u89C2\u611F\u7531 blur \u80CC\u540E\u7684
   \u6D77\u62A5\u51B3\u5B9A\uFF0C\u6D45\u8272\u4E3B\u9898+\u6DF1\u6D77\u62A5\u7684\u7EC4\u5408\u4E0B\u767D\u78E8\u7802+\u6DF1\u5B57\u4F1A\u770B\u4E0D\u6E05\uFF0C\u7528\u6237\u5B9E\u62CD\u7FFB\u8F66\uFF09\uFF1A
   \xB7 \u6697\u6D77\u62A5\uFF08\u9ED8\u8BA4\uFF0CheroTint \u5B9E\u6D4B\u5747\u4EAE <0.5\uFF09\u2192 \u53D6\u8272\u6DF1\u78E8\u7802 rgba(tint,.32) + brightness(.86)
     \u538B\u6697 + \u6D45\u5B57\uFF08N/O \u539F\u6781\u6027\uFF1Btint \u4E0E\u6D77\u62A5\u540C\u8272\u7CFB = \u81EA\u52A8\u53D6\u8272\uFF09\uFF1B
   \xB7 \u4EAE\u6D77\u62A5\uFF08body[data-fntv-hero-bright=1]\uFF0CheroTint \u5168\u56FE\u5E73\u5747\u611F\u77E5\u4EAE\u5EA6 \u22650.5\uFF09\u2192 \u767D\u78E8\u7802
     \u65E0\u538B\u6697 + \u6DF1\u5B57\uFF08P3\uFF09\u3002 */
html[data-fntv-glass] body.fnos-series-panel ${SERIES_PANEL},
html[data-fntv-glass] body.fnos-movie-panel ${MOVIE_PANEL}{
  background:linear-gradient(160deg,
    rgba(255,255,255,.06) 0%,
    rgba(255,255,255,.015) 45%,
    rgba(255,255,255,.005) 100%),
    rgba(var(--fnos-hero-tint, 25,25,26), .32) !important;
  backdrop-filter:blur(26px) saturate(155%) brightness(.86) !important;
  -webkit-backdrop-filter:blur(26px) saturate(155%) brightness(.86) !important;
  box-shadow:0 18px 54px rgba(0,0,0,.24) !important;
}
html[data-fntv-glass] body[data-fntv-hero-bright="1"].fnos-series-panel ${SERIES_PANEL},
html[data-fntv-glass] body[data-fntv-hero-bright="1"].fnos-movie-panel ${MOVIE_PANEL}{
  background:linear-gradient(160deg,
    rgba(255,255,255,.10) 0%,
    rgba(255,255,255,.03) 45%,
    rgba(255,255,255,.012) 100%),
    rgba(255,255,255,.38) !important;
  backdrop-filter:blur(26px) saturate(155%) !important;
  -webkit-backdrop-filter:blur(26px) saturate(155%) !important;
  box-shadow:0 18px 54px rgba(0,0,0,.16) !important;
}
/* P3. \u6587\u5B57\u6781\u6027\u968F\u6D77\u62A5\uFF1A\u4EAE\u6D77\u62A5 \u2192 \u9762\u677F Semi \u53D8\u91CF\u7FFB\u6DF1 + N6/O6 \u663E\u5F0F\u767D\u5B57\u7FFB\u6DF1 + \u5B63\u5361\u6587\u672C\u7FFB\u6DF1
   + \u79FB\u9664\u767D\u5B57\u9634\u5F71\uFF1B\u6697\u6D77\u62A5\u4E0D\u5339\u914D = N/O \u539F\u6D45\u5B57\u4E0E\u9634\u5F71 */
html[data-fntv-glass] body[data-fntv-hero-bright="1"].fnos-series-panel ${SERIES_PANEL},
html[data-fntv-glass] body[data-fntv-hero-bright="1"].fnos-movie-panel ${MOVIE_PANEL}{
  --semi-color-text-0:rgba(28,28,30,.92);
  --semi-color-text-1:rgba(28,28,30,.72);
  --semi-color-text-2:rgba(28,28,30,.58);
  --semi-color-text-3:rgba(28,28,30,.42);
}
html[data-fntv-glass] body[data-fntv-hero-bright="1"].fnos-series-panel ${SERIES_PANEL} > div[class*="text-justify"],
html[data-fntv-glass] body[data-fntv-hero-bright="1"].fnos-movie-panel ${MOVIE_PANEL} > div[class*="text-justify"]{
  color:rgba(28,28,30,.88) !important; text-shadow:none !important;
}
html[data-fntv-glass] body[data-fntv-hero-bright="1"].fnos-series-panel ${SERIES_PANEL} [data-id="details"] p{
  color:rgba(28,28,30,.9) !important; text-shadow:none !important;
}
html[data-fntv-glass] body[data-fntv-hero-bright="1"].fnos-series-panel ${SERIES_PANEL} [data-id="details"] p + p{
  color:rgba(28,28,30,.55) !important;
}
/* P4. \u4EAE\u6D77\u62A5\u6D45\u78E8\u7802\u4E0A\u5361\u6EDA\u52A8\u6761\u6539\u6DF1\u8272\u53EF\u89C1 */
html[data-fntv-glass] body[data-fntv-hero-bright="1"].fnos-series-panel ${SERIES_PANEL} > .fnos-beautify-card,
html[data-fntv-glass] body[data-fntv-hero-bright="1"].fnos-movie-panel ${MOVIE_PANEL} > .fnos-beautify-card{
  scrollbar-color:rgba(0,0,0,.22) transparent !important;
}
`;
  function injectBeautifyStyle() {
    if (document.getElementById(STYLE_ID2)) return;
    const st = document.createElement("style");
    st.id = STYLE_ID2;
    st.textContent = BEAUTIFY_CSS;
    (document.head || document.documentElement).appendChild(st);
  }

  // src/preload/plugins/embyWall/detail/backdrop.ts
  var BACKDROP_ID = "fnos-detail-backdrop";
  var INSTANT_ID = "fnos-instant-layer";
  var CACHE_PREFIX = "fntvDetailPoster:";
  var CACHE_MAX = 24;
  var INSTANT_AUTO_HIDE = 2e3;
  var LEAVE_MS = 340;
  var _instantAutoTimer = 0;
  var _instantRemoveTimer = 0;
  var _currentBg = "";
  var _activeIsA = true;
  var _removeTimer = 0;
  function _targetOpacity() {
    return "var(--fnos-backdrop-img-opacity,.30)";
  }
  function _buildLayer() {
    const layer = document.createElement("div");
    layer.id = BACKDROP_ID;
    layer.className = "fnos-detail-backdrop";
    for (let i = 0; i < 2; i++) {
      const bg = document.createElement("div");
      bg.className = "fnos-detail-backdrop__img";
      bg.style.opacity = i === 0 ? _targetOpacity() : "0";
      layer.appendChild(bg);
    }
    const scrim = document.createElement("div");
    scrim.className = "fnos-detail-backdrop__scrim";
    layer.appendChild(scrim);
    document.body.appendChild(layer);
    _activeIsA = true;
    _currentBg = "";
    return layer;
  }
  function _getLayer() {
    return document.getElementById(BACKDROP_ID);
  }
  function injectBackdrop(hero) {
    clearTimeout(_removeTimer);
    let layer = _getLayer();
    if (layer) layer.classList.remove("is-leaving");
    if (!layer) layer = _buildLayer();
    const img = findHeroBackdropImg(hero);
    const src = img ? img.currentSrc || img.src || "" : "";
    if (!src) {
      if (_currentBg) _crossfade("");
      return;
    }
    if (src === _currentBg) return;
    _crossfade(src);
  }
  function _crossfade(src) {
    const layer = _getLayer();
    if (!layer) return;
    const layers = layer.querySelectorAll(".fnos-detail-backdrop__img");
    if (layers.length < 2) return;
    const from = layers[_activeIsA ? 0 : 1];
    const to = layers[_activeIsA ? 1 : 0];
    const activate = () => {
      to.style.opacity = src ? _targetOpacity() : "0";
      from.style.opacity = "0";
      _activeIsA = !_activeIsA;
      _currentBg = src;
    };
    if (!src) {
      activate();
      return;
    }
    to.style.backgroundImage = `url("${src}")`;
    const pre = new Image();
    pre.onload = () => {
      if (to.style.backgroundImage) activate();
    };
    pre.onerror = () => {
    };
    pre.src = src;
  }
  function removeBackdrop() {
    const layer = _getLayer();
    if (!layer) return;
    if (layer.classList.contains("is-leaving")) return;
    layer.classList.add("is-leaving");
    clearTimeout(_removeTimer);
    _removeTimer = window.setTimeout(() => {
      const el = document.getElementById(BACKDROP_ID);
      if (el && el.parentNode) el.parentNode.removeChild(el);
      _currentBg = "";
      _activeIsA = true;
    }, LEAVE_MS);
  }
  function _cacheKey(href) {
    return CACHE_PREFIX + href.split(/[?#]/)[0];
  }
  function cacheHeroImages(href, hero) {
    try {
      const bg = findHeroBackdropImg(hero);
      const poster = Array.from(hero.querySelectorAll("img")).filter((im) => (im.currentSrc || im.src) && im.offsetHeight >= 200 && im.offsetHeight <= 400 && im.offsetWidth < 300)[0];
      const data = {
        bg: bg ? bg.currentSrc || bg.src || "" : "",
        poster: poster ? poster.currentSrc || poster.src || "" : "",
        ts: Date.now()
      };
      if (!data.bg && !data.poster) return;
      localStorage.setItem(_cacheKey(href), JSON.stringify(data));
      _pruneCache();
    } catch (_) {
    }
  }
  function _pruneCache() {
    try {
      const keys = [];
      for (let i = 0; i < localStorage.length; i++) {
        const k = localStorage.key(i);
        if (k && k.indexOf(CACHE_PREFIX) === 0) keys.push(k);
      }
      if (keys.length <= CACHE_MAX) return;
      const items = keys.map((k) => {
        let ts = 0;
        try {
          ts = JSON.parse(localStorage.getItem(k) || "{}").ts || 0;
        } catch (_) {
        }
        return { k, ts };
      }).sort((a, b) => a.ts - b.ts);
      for (let i = 0; i < items.length - CACHE_MAX; i++) localStorage.removeItem(items[i].k);
    } catch (_) {
    }
  }
  function _readCache(href) {
    try {
      const raw = localStorage.getItem(_cacheKey(href));
      if (!raw) return null;
      const d = JSON.parse(raw);
      return { bg: d.bg || "", poster: d.poster || "" };
    } catch (_) {
      return null;
    }
  }
  function showInstantLayer(href) {
    if (document.getElementById(INSTANT_ID)) return;
    const cache = _readCache(href);
    if (!cache || !cache.poster && !cache.bg) {
      scheduleLateCover(href);
      return;
    }
    const layer = document.createElement("div");
    layer.id = INSTANT_ID;
    layer.className = "fnos-instant-layer";
    const bg = document.createElement("div");
    bg.className = "fnos-instant-layer__bg";
    if (cache.bg) bg.style.backgroundImage = `url("${cache.bg}")`;
    layer.appendChild(bg);
    const scrim = document.createElement("div");
    scrim.className = "fnos-instant-layer__scrim";
    layer.appendChild(scrim);
    if (cache.poster) {
      const body = document.createElement("div");
      body.className = "fnos-instant-layer__body";
      const poster = document.createElement("img");
      poster.className = "fnos-instant-layer__poster";
      poster.src = cache.poster;
      poster.alt = "";
      body.appendChild(poster);
      const lines = document.createElement("div");
      lines.className = "fnos-instant-layer__lines";
      [[60, 30], [40, 18], [100, 16], [92, 16], [84, 16]].forEach(([w, h]) => {
        const s = document.createElement("div");
        s.className = "fnos-instant-skel";
        s.style.width = w + "%";
        s.style.height = h + "px";
        lines.appendChild(s);
      });
      body.appendChild(lines);
      layer.appendChild(body);
    }
    document.body.appendChild(layer);
    clearTimeout(_instantAutoTimer);
    _instantAutoTimer = window.setTimeout(() => hideInstantLayer(), INSTANT_AUTO_HIDE);
  }
  var _lateCoverTimer = 0;
  function scheduleLateCover(href) {
    clearTimeout(_lateCoverTimer);
    _lateCoverTimer = window.setTimeout(() => {
      if (document.getElementById(INSTANT_ID)) return;
      if (location.href.split(/[?#]/)[0] !== href) return;
      const v = findActiveDetailView();
      const hero = v ? findDetailHero(v) : null;
      const img = hero ? findHeroBackdropImg(hero) : null;
      if (!img) return;
      const src = img.currentSrc || img.src || "";
      if (!src || img.complete) return;
      const layer = document.createElement("div");
      layer.id = INSTANT_ID;
      layer.className = "fnos-instant-layer";
      const bg = document.createElement("div");
      bg.className = "fnos-instant-layer__bg";
      bg.style.backgroundImage = `url("${src}")`;
      layer.appendChild(bg);
      const scrim = document.createElement("div");
      scrim.className = "fnos-instant-layer__scrim";
      layer.appendChild(scrim);
      document.body.appendChild(layer);
      clearTimeout(_instantAutoTimer);
      _instantAutoTimer = window.setTimeout(() => hideInstantLayer(), INSTANT_AUTO_HIDE);
      try {
        logger_default.info("[backdrop] \u9996\u8BBF\u65E0\u7F13\u5B58\uFF1A\u5DF2\u8865\u94FA\u7EAF\u80CC\u666F\u52A0\u8F7D\u5C42\uFF08\u76D6\u4F4F\u767D\u5E95\uFF09");
      } catch {
      }
    }, 650);
  }
  function hideInstantLayer() {
    clearTimeout(_instantAutoTimer);
    const layer = document.getElementById(INSTANT_ID);
    if (!layer) return;
    if (layer.classList.contains("is-hiding")) return;
    layer.classList.add("is-hiding");
    clearTimeout(_instantRemoveTimer);
    _instantRemoveTimer = window.setTimeout(() => {
      const el = document.getElementById(INSTANT_ID);
      if (el && el.parentNode) el.parentNode.removeChild(el);
    }, 340);
  }
  function clearInstantLayer() {
    clearTimeout(_instantAutoTimer);
    clearTimeout(_instantRemoveTimer);
    const el = document.getElementById(INSTANT_ID);
    if (el && el.parentNode) el.parentNode.removeChild(el);
  }

  // src/preload/plugins/embyWall/detail/tmdbCard.ts
  init_electron();
  var CARD_ID = "fnos-beautify-tmdb-card";
  var SERIES_PANEL_SEL = 'div[class="relative box-border flex w-full flex-col px-[44px]"]';
  var SERIES_BODY_CLS = "fnos-series-panel";
  var MOVIE_PANEL_SEL = 'div[class="relative flex w-full flex-col box-border px-[46px]"]';
  var MOVIE_BODY_CLS = "fnos-movie-panel";
  var SERIES_RETRY_DELAYS = [0, 350, 900, 1800, 3e3];
  var _seriesTimers = [];
  var _seriesResizeBound = false;
  var _seriesResizeTimer = 0;
  function _isSeriesRoute() {
    return /\/v\/tv\/[a-f0-9]{32}\/?$/.test(location.pathname);
  }
  function _isMovieRoute() {
    return /\/v\/movie\/[a-f0-9]{32}\/?$/.test(location.pathname);
  }
  function _isOneLevel() {
    return _isSeriesRoute() || _isMovieRoute();
  }
  function _pagePanel() {
    const view = findActiveDetailView();
    if (!view) return null;
    return view.querySelector(_isSeriesRoute() ? SERIES_PANEL_SEL : MOVIE_PANEL_SEL);
  }
  function _fillSeriesIntro() {
    const panel = _pagePanel();
    if (!panel) return false;
    const ov = panel.querySelector(':scope > div[class*="text-justify"]');
    if (!ov) return false;
    const fiberKey = Object.keys(ov).find((k) => k.indexOf("__reactFiber") === 0);
    if (!fiberKey) return false;
    let f = ov[fiberKey];
    let full = "";
    for (let i = 0; i < 40 && f && !full; i++) {
      const p = f && f.memoizedProps;
      if (p && typeof p === "object") {
        for (const k of ["intro", "overview"]) {
          const v = p[k];
          if (typeof v === "string" && v.length > 40) {
            full = v;
            break;
          }
        }
      }
      f = f && f.return;
    }
    if (!full) return false;
    let done = false;
    const walker = document.createTreeWalker(ov, NodeFilter.SHOW_TEXT);
    let tn;
    while ((tn = walker.nextNode()) && !done) {
      const t2 = (tn.nodeValue || "").trim();
      if (t2.length > 20 && full.startsWith(t2) && t2.length < full.length) {
        tn.nodeValue = full;
        done = true;
      }
    }
    if (done) ov.classList.add("fnos-intro-full");
    return done;
  }
  function _measureSeriesPanel() {
    const panel = _pagePanel();
    if (!panel) return;
    const h = panel.getBoundingClientRect().height;
    document.body.style.setProperty("--fnos-cluster-h", Math.ceil(h + 18) + "px");
  }
  function _onSeriesResize() {
    clearTimeout(_seriesResizeTimer);
    _seriesResizeTimer = window.setTimeout(() => {
      if (!_isOneLevel()) return;
      _fillSeriesIntro();
      _measureSeriesPanel();
    }, 220);
  }
  function _clearSeriesTimers() {
    for (let i = 0; i < _seriesTimers.length; i++) clearTimeout(_seriesTimers[i]);
    _seriesTimers = [];
  }
  function _armSeriesPanel() {
    document.body.classList.add(_isSeriesRoute() ? SERIES_BODY_CLS : MOVIE_BODY_CLS);
    if (!_seriesResizeBound) {
      window.addEventListener("resize", _onSeriesResize, { passive: true });
      _seriesResizeBound = true;
    }
    _clearSeriesTimers();
    for (let i = 0; i < SERIES_RETRY_DELAYS.length; i++) {
      _seriesTimers.push(window.setTimeout(() => {
        if (!_isOneLevel()) return;
        _fillSeriesIntro();
        _measureSeriesPanel();
      }, SERIES_RETRY_DELAYS[i]));
    }
  }
  function _disarmSeriesPanel() {
    _clearSeriesTimers();
    clearTimeout(_seriesResizeTimer);
    if (_seriesResizeBound) {
      window.removeEventListener("resize", _onSeriesResize);
      _seriesResizeBound = false;
    }
    document.body.classList.remove(SERIES_BODY_CLS);
    document.body.classList.remove(MOVIE_BODY_CLS);
    document.body.style.removeProperty("--fnos-cluster-h");
  }
  var _scheduledFor = null;
  var _tmdbInfoGuid = "";
  var _tmdbInfoData = null;
  var _tmdbInfoFetchedAt = 0;
  var _tmdbInfoLoading = false;
  var _tmdbInfoError = "";
  var _tmdbMetaCache = null;
  var _seasonShowTitle = "";
  var _seasonYearText = "";
  var _seasonNumberCache = null;
  var _nativeImdb = null;
  function _resetState() {
    _tmdbInfoGuid = "";
    _tmdbInfoData = null;
    _tmdbInfoFetchedAt = 0;
    _tmdbInfoLoading = false;
    _tmdbInfoError = "";
    _tmdbMetaCache = null;
    _seasonShowTitle = "";
    _seasonYearText = "";
    _seasonNumberCache = null;
    _nativeImdb = null;
    _disarmMountRetry();
  }
  var MOUNT_RETRY_DELAYS = [300, 800, 1600, 2800, 4200];
  var _mountRetryTimer = 0;
  var _mountRetryIdx = 0;
  function _armMountRetry() {
    if (_mountRetryTimer) return;
    if (_mountRetryIdx >= MOUNT_RETRY_DELAYS.length) return;
    _mountRetryTimer = window.setTimeout(() => {
      _mountRetryTimer = 0;
      _mountRetryIdx++;
      _renderCard();
    }, MOUNT_RETRY_DELAYS[_mountRetryIdx]);
  }
  function _disarmMountRetry() {
    if (_mountRetryTimer) {
      clearTimeout(_mountRetryTimer);
      _mountRetryTimer = 0;
    }
    _mountRetryIdx = 0;
  }
  function _activeHero() {
    const view = findActiveDetailView();
    return view ? view.querySelector(DETAIL_HERO_SEL) : null;
  }
  function detailHeaderScope() {
    return _activeHero() || document.querySelector("header");
  }
  function getSeasonPageGuid() {
    const m = location.pathname.match(/\/v\/(tv|movie)\/(?:season\/)?([a-f0-9]{32})/);
    if (!m) return null;
    return { guid: m[2], mediaType: m[1] === "movie" ? "movie" : "tv" };
  }
  var _SYS_TITLE_DENY = ["\u98DE\u725B\u5F71\u89C6", "fnos"];
  function _isSysTitle(t2) {
    const s = (t2 || "").trim().toLowerCase();
    if (!s) return true;
    for (const d of _SYS_TITLE_DENY) if (s === d.toLowerCase() || s.includes(d.toLowerCase())) return true;
    return false;
  }
  function findSeasonShowTitle() {
    if (_seasonShowTitle) return _seasonShowTitle;
    const scope = detailHeaderScope();
    let best = "";
    let bestSize = 0;
    if (scope) {
      const leaves = scope.querySelectorAll("*");
      const limit = Math.min(leaves.length, 1500);
      for (let i = 0; i < limit; i++) {
        const e = leaves[i];
        if (e.children.length !== 0) continue;
        const t2 = (e.textContent || "").trim();
        if (!t2 || t2.length > 60 || _isSysTitle(t2)) continue;
        const r = e.getBoundingClientRect();
        if (r.width < 1 || r.height < 1) continue;
        const size = parseFloat(getComputedStyle(e).fontSize) || 0;
        if (size > bestSize) {
          bestSize = size;
          best = t2;
        }
      }
    }
    if (!best && document.title) {
      const parts = document.title.split(/\s*[-–—|]\s*/).map((p) => p.trim()).filter((p) => p && !_isSysTitle(p));
      best = parts.length ? parts.sort((a, b) => b.length - a.length)[0] : document.title.replace(/飞牛影视/g, "").replace(/\s*[-–—|]\s*/g, " ").trim();
      best = best.replace(/第\s*[0-9一二三四五六七八九十百]+\s*季\s*$/, "").trim();
    }
    if (best) _seasonShowTitle = best;
    return best;
  }
  function findSeasonYearText() {
    if (_seasonYearText) return _seasonYearText;
    const scope = detailHeaderScope();
    if (!scope) return "";
    const leaves = scope.querySelectorAll("*");
    const limit = Math.min(leaves.length, 2e3);
    for (let i = 0; i < limit; i++) {
      const e = leaves[i];
      if (e.children.length !== 0) continue;
      const t2 = (e.textContent || "").trim();
      if (/^((19|20)\d{2})\s*年?$/.test(t2)) {
        _seasonYearText = t2;
        return t2;
      }
    }
    return "";
  }
  function cnNumToInt(s) {
    const map = { \u96F6: 0, \u4E00: 1, \u4E8C: 2, \u4E09: 3, \u56DB: 4, \u4E94: 5, \u516D: 6, \u4E03: 7, \u516B: 8, \u4E5D: 9 };
    if (/^\d+$/.test(s)) return parseInt(s, 10);
    if (s === "\u5341") return 10;
    const m1 = s.match(/^十([一二三四五六七八九])$/);
    if (m1) return 10 + map[m1[1]];
    const m2 = s.match(/^([一二三四五六七八九])十([一二三四五六七八九])?$/);
    if (m2) return map[m2[1]] * 10 + (m2[2] ? map[m2[2]] : 0);
    return NaN;
  }
  function findSeasonNumber() {
    if (_seasonNumberCache !== null) return _seasonNumberCache;
    const scope = detailHeaderScope();
    if (scope) {
      const leaves = scope.querySelectorAll("*");
      const limit = Math.min(leaves.length, 1500);
      for (let i = 0; i < limit; i++) {
        const e = leaves[i];
        if (e.children.length !== 0) continue;
        const t2 = (e.textContent || "").trim();
        const m = t2.match(/^第\s*([0-9一二三四五六七八九十]+)\s*季$/) || t2.match(/^Season\s*(\d{1,3})$/i) || t2.match(/^S(\d{1,3})$/);
        if (m) {
          const n = /^\d+$/.test(m[1]) ? parseInt(m[1], 10) : cnNumToInt(m[1]);
          if (!isNaN(n)) {
            _seasonNumberCache = n;
            return n;
          }
        }
      }
    }
    return null;
  }
  async function loadShowMeta() {
    var _a, _b, _c;
    const page = getSeasonPageGuid();
    if (!page) return null;
    if (_tmdbMetaCache && _tmdbMetaCache.guid === page.guid) return _tmdbMetaCache;
    let title = "", year = "", tmdbId = "";
    try {
      const data = await fnosGetEditDetail(location.origin, page.guid);
      if (data) {
        title = String(data.title || data.name || "").trim();
        if (_isSysTitle(title)) title = "";
        const yRaw = data.year || data.production_year || data.first_aired || data.premiere_date || data.date_created || "";
        const ym = String(yRaw).match(/(\d{4})/);
        if (ym) year = ym[1];
        tmdbId = extractTmdbId(data) || "";
        if (_seasonNumberCache === null) {
          const sn = (_c = (_b = (_a = data.index_number) != null ? _a : data.IndexNumber) != null ? _b : data.index) != null ? _c : data.season_number;
          if (typeof sn === "number" && !isNaN(sn)) _seasonNumberCache = sn;
        }
      }
    } catch (e) {
      dlog("[lc-980] getEditDetail \u5931\u8D25, \u9000\u56DE\u9875\u9762\u89E3\u6790: " + String(e).substring(0, 60));
    }
    if (!title) title = findSeasonShowTitle();
    if (!year) year = findSeasonYearText().replace(/\D/g, "").slice(0, 4);
    const meta = { guid: page.guid, title, year, tmdbId, mediaType: page.mediaType, seasonNumber: findSeasonNumber() };
    _tmdbMetaCache = meta;
    dlog("[lc-980] loadShowMeta: " + JSON.stringify(meta));
    return meta;
  }
  function collectNativeImdb() {
    try {
      const a = Array.from(document.querySelectorAll("a")).find((el) => /imdb\.com\/title\//i.test(el.getAttribute("href") || ""));
      if (!a) {
        _nativeImdb = null;
        return null;
      }
      _nativeImdb = { href: (a.getAttribute("href") || "").trim(), text: ((a.textContent || "").trim() || "IMDb").substring(0, 40) };
      return _nativeImdb;
    } catch (_) {
      _nativeImdb = null;
      return null;
    }
  }
  function esc(s) {
    return String(s == null ? "" : s).replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;").replace(/'/g, "&#39;");
  }
  function shortTime(ts) {
    if (!ts) return "";
    const d = new Date(ts);
    const p = (n) => n < 10 ? "0" + n : String(n);
    return p(d.getMonth() + 1) + "-" + p(d.getDate()) + " " + p(d.getHours()) + ":" + p(d.getMinutes());
  }
  function runtime(min) {
    if (!min) return "";
    const h = Math.floor(min / 60), m = min % 60;
    return h ? h + " \u5C0F\u65F6" + (m ? " " + m + " \u5206" : "") : m + " \u5206";
  }
  function starsHtml(rating) {
    const pct = Math.max(0, Math.min(100, rating / 10 * 100));
    return `<span class="fnos-showinfo__stars"><span class="fnos-showinfo__stars-bg">\u2605\u2605\u2605\u2605\u2605</span><span class="fnos-showinfo__stars-fg" style="width:${pct.toFixed(1)}%">\u2605\u2605\u2605\u2605\u2605</span></span>`;
  }
  function safeUrl(u) {
    const s = String(u == null ? "" : u).trim();
    return /^https?:\/\//i.test(s) ? s : "";
  }
  var STATUS_CN = {
    "Returning Series": "\u8FDE\u8F7D\u4E2D",
    "Ended": "\u5DF2\u5B8C\u7ED3",
    "Canceled": "\u5DF2\u53D6\u6D88",
    "In Production": "\u5236\u4F5C\u4E2D",
    "Planned": "\u8BA1\u5212\u4E2D",
    "Pilot": "\u8BD5\u64AD\u96C6",
    "Released": "\u5DF2\u4E0A\u6620",
    "Post Production": "\u540E\u671F\u5236\u4F5C",
    "Rumored": "\u4F20\u95FB\u4E2D"
  };
  var TYPE_CN = {
    Scripted: "\u5267\u672C\u5267",
    Reality: "\u771F\u4EBA\u79C0",
    Talk: "\u8BBF\u8C08",
    Documentary: "\u7EAA\u5F55\u7247",
    Miniseries: "\u9650\u5B9A\u5267",
    News: "\u65B0\u95FB",
    Kids: "\u5C11\u513F"
  };
  var COUNTRY_CN = {
    JP: "\u65E5\u672C",
    KR: "\u97E9\u56FD",
    US: "\u7F8E\u56FD",
    GB: "\u82F1\u56FD",
    CN: "\u4E2D\u56FD",
    HK: "\u4E2D\u56FD\u9999\u6E2F",
    TW: "\u4E2D\u56FD\u53F0\u6E7E",
    FR: "\u6CD5\u56FD",
    DE: "\u5FB7\u56FD",
    ES: "\u897F\u73ED\u7259",
    IT: "\u610F\u5927\u5229",
    CA: "\u52A0\u62FF\u5927",
    AU: "\u6FB3\u5927\u5229\u4E9A",
    NZ: "\u65B0\u897F\u5170",
    RU: "\u4FC4\u7F57\u65AF",
    IN: "\u5370\u5EA6",
    TH: "\u6CF0\u56FD",
    VN: "\u8D8A\u5357",
    ID: "\u5370\u5EA6\u5C3C\u897F\u4E9A",
    MY: "\u9A6C\u6765\u897F\u4E9A",
    SG: "\u65B0\u52A0\u5761",
    PH: "\u83F2\u5F8B\u5BBE",
    BR: "\u5DF4\u897F",
    MX: "\u58A8\u897F\u54E5",
    AR: "\u963F\u6839\u5EF7",
    CL: "\u667A\u5229",
    SE: "\u745E\u5178",
    NO: "\u632A\u5A01",
    DK: "\u4E39\u9EA6",
    FI: "\u82AC\u5170",
    NL: "\u8377\u5170",
    BE: "\u6BD4\u5229\u65F6",
    CH: "\u745E\u58EB",
    AT: "\u5965\u5730\u5229",
    PL: "\u6CE2\u5170",
    CZ: "\u6377\u514B",
    HU: "\u5308\u7259\u5229",
    GR: "\u5E0C\u814A",
    PT: "\u8461\u8404\u7259",
    IE: "\u7231\u5C14\u5170",
    TR: "\u571F\u8033\u5176",
    UA: "\u4E4C\u514B\u5170",
    IL: "\u4EE5\u8272\u5217",
    SA: "\u6C99\u7279\u963F\u62C9\u4F2F",
    AE: "\u963F\u8054\u914B",
    EG: "\u57C3\u53CA",
    ZA: "\u5357\u975E",
    IS: "\u51B0\u5C9B",
    RO: "\u7F57\u9A6C\u5C3C\u4E9A",
    BG: "\u4FDD\u52A0\u5229\u4E9A",
    HR: "\u514B\u7F57\u5730\u4E9A",
    RS: "\u585E\u5C14\u7EF4\u4E9A",
    SK: "\u65AF\u6D1B\u4F10\u514B"
  };
  var LANG_CN = {
    ja: "\u65E5\u8BED",
    ko: "\u97E9\u8BED",
    zh: "\u666E\u901A\u8BDD",
    cn: "\u7CA4\u8BED",
    en: "\u82F1\u8BED",
    fr: "\u6CD5\u8BED",
    de: "\u5FB7\u8BED",
    es: "\u897F\u73ED\u7259\u8BED",
    it: "\u610F\u5927\u5229\u8BED",
    pt: "\u8461\u8404\u7259\u8BED",
    ru: "\u4FC4\u8BED",
    th: "\u6CF0\u8BED",
    vi: "\u8D8A\u5357\u8BED",
    id: "\u5370\u5C3C\u8BED",
    ms: "\u9A6C\u6765\u8BED",
    hi: "\u5370\u5730\u8BED",
    ar: "\u963F\u62C9\u4F2F\u8BED",
    tr: "\u571F\u8033\u5176\u8BED",
    pl: "\u6CE2\u5170\u8BED",
    nl: "\u8377\u5170\u8BED",
    sv: "\u745E\u5178\u8BED",
    no: "\u632A\u5A01\u8BED",
    da: "\u4E39\u9EA6\u8BED",
    fi: "\u82AC\u5170\u8BED",
    cs: "\u6377\u514B\u8BED",
    hu: "\u5308\u7259\u5229\u8BED",
    el: "\u5E0C\u814A\u8BED",
    he: "\u5E0C\u4F2F\u6765\u8BED",
    uk: "\u4E4C\u514B\u5170\u8BED",
    ro: "\u7F57\u9A6C\u5C3C\u4E9A\u8BED",
    bg: "\u4FDD\u52A0\u5229\u4E9A\u8BED",
    sr: "\u585E\u5C14\u7EF4\u4E9A\u8BED",
    hr: "\u514B\u7F57\u5730\u4E9A\u8BED",
    sk: "\u65AF\u6D1B\u4F10\u514B\u8BED",
    sl: "\u65AF\u6D1B\u6587\u5C3C\u4E9A\u8BED",
    et: "\u7231\u6C99\u5C3C\u4E9A\u8BED",
    lv: "\u62C9\u8131\u7EF4\u4E9A\u8BED",
    lt: "\u7ACB\u9676\u5B9B\u8BED",
    is: "\u51B0\u5C9B\u8BED",
    ca: "\u52A0\u6CF0\u7F57\u5C3C\u4E9A\u8BED",
    eu: "\u5DF4\u65AF\u514B\u8BED",
    gl: "\u52A0\u5229\u897F\u4E9A\u8BED",
    la: "\u62C9\u4E01\u8BED",
    bn: "\u5B5F\u52A0\u62C9\u8BED",
    ta: "\u6CF0\u7C73\u5C14\u8BED",
    te: "\u6CF0\u5362\u56FA\u8BED",
    ur: "\u4E4C\u5C14\u90FD\u8BED",
    fa: "\u6CE2\u65AF\u8BED",
    sw: "\u65AF\u74E6\u5E0C\u91CC\u8BED",
    fil: "\u83F2\u5F8B\u5BBE\u8BED",
    my: "\u7F05\u7538\u8BED",
    km: "\u9AD8\u68C9\u8BED",
    lo: "\u8001\u631D\u8BED",
    mn: "\u8499\u53E4\u8BED",
    ne: "\u5C3C\u6CCA\u5C14\u8BED",
    si: "\u50E7\u4F3D\u7F57\u8BED",
    ka: "\u683C\u9C81\u5409\u4E9A\u8BED",
    hy: "\u4E9A\u7F8E\u5C3C\u4E9A\u8BED",
    az: "\u963F\u585E\u62DC\u7586\u8BED",
    kk: "\u54C8\u8428\u514B\u8BED",
    uz: "\u4E4C\u5179\u522B\u514B\u8BED",
    ku: "\u5E93\u5C14\u5FB7\u8BED",
    mt: "\u9A6C\u8033\u4ED6\u8BED",
    mk: "\u9A6C\u5176\u987F\u8BED",
    sq: "\u963F\u5C14\u5DF4\u5C3C\u4E9A\u8BED",
    bs: "\u6CE2\u65AF\u5C3C\u4E9A\u8BED",
    af: "\u5357\u975E\u8377\u5170\u8BED"
  };
  function mapList(codes, table, fallback, max = 6) {
    const src = Array.isArray(codes) && codes.length ? codes : Array.isArray(fallback) ? fallback : [];
    const out = [];
    for (let i = 0; i < src.length && out.length < max; i++) {
      const raw = String(src[i] == null ? "" : src[i]).trim();
      if (!raw) continue;
      const v = table[raw] || table[raw.toLowerCase()] || table[raw.toUpperCase()] || raw;
      if (out.indexOf(v) === -1) out.push(v);
    }
    return out;
  }
  function handle(v) {
    const s = String(v == null ? "" : v).trim();
    return /^[A-Za-z0-9_.\-]{1,60}$/.test(s) ? s : "";
  }
  var STILL_MAX = 3;
  var IMG_BASE = "https://image.tmdb.org/t/p/w500";
  var STILL_HIRES = "https://image.tmdb.org/t/p/w1280";
  function buildCardHtml(d, opts) {
    const full = !(opts == null ? void 0 : opts.fromStillsOnly);
    const blocks = [];
    const inline = (list, max = 8) => Array.isArray(list) && list.length ? esc(list.slice(0, max).filter(Boolean).join(" \xB7 ")) : "";
    const rowHtml = (k, v) => `<div class="fnos-showinfo__row"><span class="fnos-showinfo__k">${esc(k)}</span><span class="fnos-showinfo__v">${v}</span></div>`;
    const sec = (title, body) => `<div class="fnos-showinfo__block fnos-showinfo__sec"><div class="fnos-showinfo__sec-t">${esc(title)}</div>${body}</div>`;
    if (full && d.rating) {
      const r = Number(d.rating);
      const votes = d.votes ? `<span class="fnos-showinfo__votes">${esc(Number(d.votes).toLocaleString("zh-CN"))} \u4EBA\u8BC4\u5206</span>` : "";
      blocks.push(
        `<div class="fnos-showinfo__block fnos-showinfo__score"><div class="fnos-showinfo__rating"><span class="fnos-showinfo__num">${r.toFixed(1)}</span><span class="fnos-showinfo__outof">\u204410</span></div><div class="fnos-showinfo__rsub">${starsHtml(r)}${votes}</div></div>`
      );
    }
    if (full && d.tagline && String(d.tagline).trim() && d.tagline !== d.overview) {
      blocks.push(`<div class="fnos-showinfo__block fnos-showinfo__tag">${esc(d.tagline)}</div>`);
    }
    const metaMain = [];
    if (d.year) metaMain.push(String(d.year));
    if (Array.isArray(d.genres) && d.genres.length) metaMain.push(...d.genres.slice(0, 4).map(String).filter(Boolean));
    const metaSub = [];
    if (d.seasons) metaSub.push(d.seasons + " \u5B63");
    if (d.episodes) metaSub.push(d.episodes + " \u96C6");
    const st = STATUS_CN[d.status] || d.status || "";
    if (st) metaSub.push(String(st));
    if (d.runtimeAvg) {
      const lo = Number(d.runtimeMin) || Number(d.runtimeAvg);
      const hi = Number(d.runtimeMax) || Number(d.runtimeAvg);
      metaSub.push(lo !== hi && hi <= 90 ? "\u5355\u96C6 " + lo + "\u2013" + hi + " \u5206" : "\u5355\u96C6 " + runtime(Number(d.runtimeAvg)));
    }
    if (full && (metaMain.length || metaSub.length)) {
      blocks.push(
        '<div class="fnos-showinfo__block fnos-showinfo__meta">' + (metaMain.length ? `<div>${esc(metaMain.join(" \xB7 "))}</div>` : "") + (metaSub.length ? `<div class="fnos-showinfo__meta-sub">${esc(metaSub.join(" \xB7 "))}</div>` : "") + "</div>"
      );
    }
    const rows = [];
    const row = (k, v) => {
      if (v) rows.push(rowHtml(k, v));
    };
    const dates = [];
    if (d.airDate) dates.push(String(d.airDate));
    if (d.lastAirDate && d.lastAirDate !== d.airDate) dates.push(String(d.lastAirDate));
    row("\u9996\u64AD", esc(dates.join(" \u2014 ")));
    if (d.nextEpisode) {
      const ne = d.nextEpisode;
      const bits = [];
      if (ne.episodeNumber) bits.push("\u7B2C " + ne.episodeNumber + " \u96C6");
      if (ne.airDate) bits.push(String(ne.airDate));
      const nm = String(ne.name || "").trim();
      if (nm && !/^(第\s*\d+\s*[集话話期]|episode\s*\d+|#\d+|\d+)$/i.test(nm)) bits.push("\u300A" + nm + "\u300B");
      row("\u4E0B\u4E00\u96C6", esc(bits.join(" \xB7 ")));
    }
    row("\u5E73\u53F0", inline(d.networks, 4));
    if (d.showType) row("\u5F62\u5F0F", esc(TYPE_CN[d.showType] || d.showType));
    const ctry = mapList(d.countryCodes, COUNTRY_CN, d.countries, 5);
    if (ctry.length) row("\u5730\u533A", esc(ctry.join(" \xB7 ")));
    const langs = mapList(d.languageCodes, LANG_CN, d.languages, 5);
    if (langs.length) row("\u8BED\u8A00", esc(langs.join(" \xB7 ")));
    const certs = (Array.isArray(d.certifications) ? d.certifications : []).filter((c) => c && c.rating);
    if (certs.length) {
      row("\u5206\u7EA7", esc(certs.slice(0, 4).map((c) => (c.region ? c.region + " " : "") + c.rating).join(" \xB7 ")));
    } else if (d.certification) {
      row("\u5206\u7EA7", esc(d.certification));
    }
    if (d.originalTitle && d.originalTitle !== d.title) row("\u539F\u540D", esc(d.originalTitle));
    if (full && rows.length) blocks.push(`<div class="fnos-showinfo__block fnos-showinfo__facts">${rows.join("")}</div>`);
    const crew = [];
    const crow = (k, list, max) => {
      const v = inline(list, max);
      if (v) crew.push(rowHtml(k, v));
    };
    crow("\u521B\u4F5C\u8005", d.createdBy, 4);
    crow("\u5BFC\u6F14", d.directors, 4);
    crow("\u7F16\u5267", d.writers, 6);
    crow("\u4F5C\u66F2", d.composers, 3);
    crow("\u5236\u7247", d.producers, 4);
    crow("\u8BBE\u8BA1", d.designers, 4);
    crow("\u5236\u4F5C", d.companies, 4);
    if (full && crew.length) blocks.push(sec("\u4E3B\u521B", `<div class="fnos-showinfo__facts">${crew.join("")}</div>`));
    const sn = d.season;
    if (full && sn && (sn.episodeCount || sn.airDate || sn.voteAverage)) {
      const bits = [];
      if (sn.episodeCount) bits.push(sn.episodeCount + " \u96C6");
      if (sn.airDate) bits.push("\u9996\u64AD " + sn.airDate);
      if (sn.voteAverage) bits.push("\u8BC4\u5206 " + Number(sn.voteAverage).toFixed(1));
      const t2 = typeof sn.seasonNumber === "number" ? "\u7B2C " + sn.seasonNumber + " \u5B63" : sn.name || "\u672C\u5B63";
      blocks.push(sec(t2, `<div class="fnos-showinfo__meta-sub">${esc(bits.join(" \xB7 "))}</div>`));
    }
    const stills = (Array.isArray(d.backdrops) ? d.backdrops : []).filter(Boolean).slice(0, STILL_MAX);
    if (stills.length) {
      blocks.push('<div class="fnos-showinfo__block fnos-showinfo__sec fnos-showinfo__stills-sec"><div class="fnos-showinfo__sec-t">\u5267\u7167</div><div class="fnos-showinfo__stills">' + stills.map(() => '<img class="fnos-showinfo__still" alt="" decoding="async">').join("") + "</div></div>");
    }
    const recs = (Array.isArray(d.recommendations) ? d.recommendations : []).filter((r) => r && r.title);
    if (recs.length) {
      const items = recs.slice(0, 8).map((r) => {
        const u = safeUrl(r.url);
        const label = esc(r.title + (r.year ? " (" + r.year + ")" : ""));
        return u ? `<a href="${esc(u)}" target="_blank" rel="noopener">${label}</a>` : label;
      });
      blocks.push(sec("\u76F8\u4F3C\u5267\u96C6", `<div class="fnos-showinfo__recs">${items.join("<i>\xB7</i>")}</div>`));
    }
    const more = [];
    const mrow = (k, v) => {
      if (v) more.push(rowHtml(k, v));
    };
    mrow("\u522B\u540D", inline(d.aliases, 6));
    mrow("\u5173\u952E\u8BCD", inline(d.keywords, 12));
    mrow("\u5728\u7EBF\u770B", inline(d.providers, 6));
    if (d.popularity) mrow("\u70ED\u5EA6", esc(Math.round(Number(d.popularity)).toLocaleString("zh-CN")));
    const ex0 = d.externalIds || {};
    const ids = [];
    if (d.tmdbId) ids.push("TMDB " + d.tmdbId);
    if (ex0.tvdb) ids.push("TVDB " + ex0.tvdb);
    if (ex0.wikidata) ids.push(String(ex0.wikidata));
    if (ids.length) mrow("\u7F16\u53F7", esc(ids.join(" \xB7 ")));
    if (more.length) blocks.push(sec("\u66F4\u591A", `<div class="fnos-showinfo__facts">${more.join("")}</div>`));
    const links = [];
    const link = (href, text) => {
      const u = safeUrl(href);
      if (u && text) links.push(`<a href="${esc(u)}" target="_blank" rel="noopener">${esc(text)}</a>`);
    };
    if (d.url) link(d.url, "TMDB");
    const ex = d.externalIds || {};
    const imdb = ex.imdb ? "https://www.imdb.com/title/" + ex.imdb : _nativeImdb ? _nativeImdb.href : "";
    if (imdb) link(imdb, "IMDb");
    if (d.trailerKey) link("https://www.youtube.com/watch?v=" + d.trailerKey, "\u9884\u544A\u7247");
    if (d.homepage) link(d.homepage, "\u5B98\u7F51");
    const ig = handle(ex.instagram);
    if (ig) link("https://www.instagram.com/" + ig, "Instagram");
    const tw = handle(ex.twitter);
    if (tw) link("https://x.com/" + tw, "X");
    const fb = handle(ex.facebook);
    if (fb) link("https://www.facebook.com/" + fb, "Facebook");
    const wd = /^Q\d{1,12}$/.test(String(ex.wikidata || "")) ? String(ex.wikidata) : "";
    if (wd) link("https://www.wikidata.org/wiki/" + wd, "Wikidata");
    const tvdb = /^\d{1,12}$/.test(String(ex.tvdb || "")) ? String(ex.tvdb) : "";
    if (tvdb) link("https://thetvdb.com/dereferrer/series/" + tvdb, "TVDB");
    if (links.length) blocks.push(`<div class="fnos-showinfo__block fnos-showinfo__links">${links.join("<span>\xB7</span>")}</div>`);
    return blocks.join("");
  }
  function seasonSkeletonHtml() {
    return '<div class="fnos-showinfo__skel" aria-hidden="true"><div class="fnos-showinfo__skel-stills"><i></i><i></i><i></i></div><div class="fnos-showinfo__skel-sec"><i class="fnos-showinfo__skel-t"></i><i class="fnos-showinfo__skel-l" style="width:88%"></i><i class="fnos-showinfo__skel-l" style="width:62%"></i><i class="fnos-showinfo__skel-l" style="width:74%"></i></div><div class="fnos-showinfo__skel-links"><i></i><i></i><i></i><i></i></div></div>';
  }
  async function _fillStills(card, paths) {
    const imgs = Array.from(card.querySelectorAll(".fnos-showinfo__still"));
    if (!imgs.length) return;
    const ok = await Promise.all(imgs.map(async (img, i) => {
      const p = paths[i];
      if (!p) return false;
      try {
        const r = await ipcRenderer.invoke("tmdb:image", IMG_BASE + p);
        if (r && r.ok && r.dataUrl && document.body.contains(img)) {
          img.src = r.dataUrl;
          img.classList.add("is-ready");
          return true;
        }
      } catch (_) {
      }
      if (document.body.contains(img) && img.parentNode) img.parentNode.removeChild(img);
      return false;
    }));
    if (ok.some(Boolean)) return;
    const s = card.querySelector(".fnos-showinfo__stills-sec");
    if (s && s.parentNode) s.parentNode.removeChild(s);
  }
  var _lbKeyHandler = null;
  function closeStillLightbox() {
    const ov = document.getElementById("fntv-still-lightbox");
    if (ov && ov.parentNode) ov.parentNode.removeChild(ov);
    if (_lbKeyHandler) {
      document.removeEventListener("keydown", _lbKeyHandler, true);
      _lbKeyHandler = null;
    }
  }
  function openStillLightbox(startIdx) {
    if (document.getElementById("fntv-still-lightbox")) return;
    const paths = _tmdbInfoData && Array.isArray(_tmdbInfoData.backdrops) ? _tmdbInfoData.backdrops.filter(Boolean) : [];
    const n = paths.length;
    if (!n) return;
    const card = document.getElementById(CARD_ID);
    const thumbs = card ? Array.from(card.querySelectorAll("img.fnos-showinfo__still")) : [];
    const quick = paths.map((_, i) => thumbs[i] && thumbs[i].src ? thumbs[i].src : "");
    const ov = document.createElement("div");
    ov.id = "fntv-still-lightbox";
    ov.style.cssText = "position:fixed;inset:0;z-index:2147483602;display:flex;align-items:center;justify-content:center;background:rgba(8,7,14,.82);backdrop-filter:blur(6px);-webkit-backdrop-filter:blur(6px);-webkit-app-region:no-drag;app-region:no-drag;";
    const img = document.createElement("img");
    img.alt = "\u5267\u7167";
    img.draggable = false;
    img.style.cssText = "max-width:75vw;max-height:82vh;width:auto;height:auto;object-fit:contain;border-radius:10px;box-shadow:0 24px 80px rgba(0,0,0,.55);transition:opacity .16s ease;user-select:none;-webkit-user-drag:none;";
    img.addEventListener("click", (e) => e.stopPropagation());
    ov.appendChild(img);
    const counter = document.createElement("div");
    counter.style.cssText = "position:absolute;bottom:18px;left:50%;transform:translateX(-50%);padding:4px 14px;border-radius:999px;font-size:12px;font-weight:600;color:rgba(255,255,255,.88);background:rgba(20,18,28,.62);border:1px solid rgba(255,255,255,.14);backdrop-filter:blur(8px);-webkit-backdrop-filter:blur(8px);";
    ov.appendChild(counter);
    const loadTip = document.createElement("div");
    loadTip.textContent = "\u9AD8\u6E05\u52A0\u8F7D\u4E2D\u2026";
    loadTip.style.cssText = "position:absolute;bottom:56px;left:50%;transform:translateX(-50%);padding:4px 14px;border-radius:999px;font-size:11px;color:rgba(255,255,255,.72);background:rgba(20,18,28,.62);display:none;";
    ov.appendChild(loadTip);
    const mkNav = (side) => {
      const b = document.createElement("button");
      b.type = "button";
      b.setAttribute("aria-label", side === "left" ? "\u4E0A\u4E00\u5F20" : "\u4E0B\u4E00\u5F20");
      b.style.cssText = "position:absolute;top:50%;" + (side === "left" ? "left:22px;" : "right:22px;") + "transform:translateY(-50%);width:48px;height:48px;border-radius:50%;cursor:pointer;border:1px solid rgba(255,255,255,.22);background:rgba(20,18,28,.66);color:#fff;display:flex;align-items:center;justify-content:center;backdrop-filter:blur(8px);-webkit-backdrop-filter:blur(8px);transition:background .15s;z-index:2;";
      b.innerHTML = side === "left" ? '<svg width="18" height="18" viewBox="0 0 18 18" fill="none"><path d="M11.5 3.5L6 9l5.5 5.5" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"/></svg>' : '<svg width="18" height="18" viewBox="0 0 18 18" fill="none"><path d="M6.5 3.5L12 9l-5.5 5.5" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"/></svg>';
      b.addEventListener("mouseenter", () => {
        b.style.background = "rgba(64,56,92,.88)";
      });
      b.addEventListener("mouseleave", () => {
        b.style.background = "rgba(20,18,28,.66)";
      });
      b.addEventListener("click", (e) => {
        e.stopPropagation();
        show(idx + (side === "left" ? -1 : 1));
      });
      return b;
    };
    ov.appendChild(mkNav("left"));
    ov.appendChild(mkNav("right"));
    const closeBtn = document.createElement("button");
    closeBtn.type = "button";
    closeBtn.textContent = "\u2715";
    closeBtn.setAttribute("aria-label", "\u5173\u95ED");
    closeBtn.style.cssText = "position:absolute;top:18px;right:22px;width:40px;height:40px;border-radius:50%;cursor:pointer;border:1px solid rgba(255,255,255,.22);background:rgba(20,18,28,.66);color:#fff;font-size:15px;font-weight:700;display:flex;align-items:center;justify-content:center;backdrop-filter:blur(8px);-webkit-backdrop-filter:blur(8px);transition:background .15s;";
    closeBtn.addEventListener("mouseenter", () => {
      closeBtn.style.background = "rgba(64,56,92,.88)";
    });
    closeBtn.addEventListener("mouseleave", () => {
      closeBtn.style.background = "rgba(20,18,28,.66)";
    });
    closeBtn.addEventListener("click", (e) => {
      e.stopPropagation();
      closeStillLightbox();
    });
    ov.appendChild(closeBtn);
    let idx = 0;
    let seq = 0;
    const cache = /* @__PURE__ */ new Map();
    const apply = (uri) => {
      img.style.opacity = "0";
      img.onload = () => {
        img.style.opacity = "1";
      };
      img.src = uri;
    };
    const show = (i) => {
      idx = (i % n + n) % n;
      const mySeq = ++seq;
      counter.textContent = idx + 1 + " / " + n;
      const hit = cache.get(idx);
      if (hit !== void 0) {
        loadTip.style.display = "none";
        apply(hit);
        return;
      }
      const ph = quick[idx];
      loadTip.style.display = ph ? "none" : "block";
      if (ph) apply(ph);
      void (async () => {
        try {
          const r = await ipcRenderer.invoke("tmdb:image", STILL_HIRES + paths[idx]);
          if (mySeq !== seq) return;
          if (r && r.ok && r.dataUrl) {
            cache.set(idx, r.dataUrl);
            apply(r.dataUrl);
            loadTip.style.display = "none";
          }
        } catch {
        }
      })();
    };
    ov.addEventListener("click", (e) => {
      if (e.target === ov) closeStillLightbox();
    });
    _lbKeyHandler = (e) => {
      if (e.key === "Escape") {
        e.preventDefault();
        e.stopPropagation();
        closeStillLightbox();
      } else if (e.key === "ArrowLeft") {
        e.preventDefault();
        e.stopPropagation();
        show(idx - 1);
      } else if (e.key === "ArrowRight") {
        e.preventDefault();
        e.stopPropagation();
        show(idx + 1);
      }
    };
    document.addEventListener("keydown", _lbKeyHandler, true);
    document.body.appendChild(ov);
    show(Math.max(0, Math.min(startIdx, n - 1)));
  }
  function _cardHost() {
    const hero = _activeHero();
    if (!hero || !hero.parentElement) return null;
    if (_isOneLevel()) return _pagePanel();
    const col = hero.parentElement;
    return col.children[2] || null;
  }
  function _ensureCardEl() {
    let card = document.getElementById(CARD_ID);
    if (card) return card;
    const host = _cardHost();
    if (!host) return null;
    card = document.createElement("div");
    card.id = CARD_ID;
    card.className = "fnos-beautify-card";
    if (_isOneLevel()) {
      card.setAttribute("data-fntv-glass-exclude", "1");
      host.appendChild(card);
    } else {
      card.removeAttribute("data-fntv-glass-exclude");
      host.insertBefore(card, host.firstChild || null);
    }
    return card;
  }
  function _renderCard() {
    if (_isOneLevel() && !_tmdbInfoData && !_tmdbInfoLoading && _tmdbInfoError) return;
    const card = _ensureCardEl();
    if (!card) {
      _armMountRetry();
      return;
    }
    _disarmMountRetry();
    let body = "";
    if (_tmdbInfoData) body = buildCardHtml(_tmdbInfoData, { fromStillsOnly: _isSeasonRoute() });
    else if (_tmdbInfoLoading) body = _isSeasonRoute() ? seasonSkeletonHtml() : '<div class="fnos-showinfo__loading">\u6B63\u5728\u4ECE TMDB \u83B7\u53D6\u5267\u96C6\u4FE1\u606F\u2026</div>';
    else if (_tmdbInfoError) body = `<div class="fnos-showinfo__error">${esc(_tmdbInfoError)}</div>`;
    const when = _tmdbInfoFetchedAt ? shortTime(_tmdbInfoFetchedAt) : "";
    const foot = `<div class="fnos-showinfo__foot"><span>\u6570\u636E\u6765\u6E90 TMDB${when ? " \xB7 " + esc(when) : ""}</span><button type="button" class="fnos-showinfo__refresh" title="\u4ECE TMDB \u91CD\u65B0\u83B7\u53D6\u672C\u5267\u4FE1\u606F">${_tmdbInfoLoading ? "\u83B7\u53D6\u4E2D\u2026" : "\u27F3"}</button></div>`;
    const next = body + foot;
    if (card.innerHTML === next) return;
    card.innerHTML = next;
    if (_tmdbInfoData && Array.isArray(_tmdbInfoData.backdrops) && _tmdbInfoData.backdrops.length) {
      void _fillStills(card, _tmdbInfoData.backdrops);
    }
    const btn = card.querySelector(".fnos-showinfo__refresh");
    if (btn) btn.addEventListener("click", (e) => {
      e.preventDefault();
      e.stopPropagation();
      if (!_tmdbInfoLoading) _fetch(true);
    });
    const stills = card.querySelector(".fnos-showinfo__stills");
    if (stills) {
      stills.style.cursor = "zoom-in";
      stills.onclick = (e) => {
        const target = e.target;
        const img = target ? target.closest("img.fnos-showinfo__still") : null;
        if (!img) return;
        e.preventDefault();
        e.stopPropagation();
        const imgs = Array.from(stills.querySelectorAll("img"));
        openStillLightbox(Math.max(0, imgs.indexOf(img)));
      };
    }
  }
  function _fetch(force = false) {
    const page = getSeasonPageGuid();
    if (!page) return;
    if (!force && _tmdbInfoGuid === page.guid && _tmdbInfoData) {
      _renderCard();
      return;
    }
    if (_tmdbInfoLoading) return;
    _tmdbInfoLoading = true;
    _tmdbInfoGuid = page.guid;
    if (force) _tmdbInfoError = "";
    collectNativeImdb();
    _renderCard();
    void (async () => {
      try {
        const meta = await loadShowMeta();
        if (!meta) {
          _tmdbInfoLoading = false;
          _tmdbInfoError = "\u5F53\u524D\u9875\u9762\u4E0D\u662F\u5B63/\u8BE6\u60C5\u8DEF\u7531";
          _renderCard();
          return;
        }
        const r = await ipcRenderer.invoke("tmdb:show", {
          tmdbId: meta.tmdbId || void 0,
          title: meta.title || void 0,
          year: meta.year || void 0,
          mediaType: meta.mediaType,
          seasonNumber: meta.seasonNumber === null ? void 0 : meta.seasonNumber,
          force: !!force
        });
        if (r && r.ok && r.data) {
          _tmdbInfoData = r.data;
          _tmdbInfoFetchedAt = r.fetchedAt || Date.now();
          _tmdbInfoError = "";
          log("[lc-980] TMDB \u5361\u5C31\u7EEA: " + (r.data.title || ""));
        } else {
          _tmdbInfoError = r && r.error || "TMDB \u83B7\u53D6\u5931\u8D25";
          if (_isOneLevel()) {
            const c = document.getElementById(CARD_ID);
            if (c && c.parentNode) c.parentNode.removeChild(c);
          }
        }
      } catch (e) {
        _tmdbInfoError = String(e).substring(0, 120);
        if (_isOneLevel()) {
          const c = document.getElementById(CARD_ID);
          if (c && c.parentNode) c.parentNode.removeChild(c);
        }
      } finally {
        _tmdbInfoLoading = false;
        if (getSeasonPageGuid()) _renderCard();
      }
    })();
  }
  function _isSeasonRoute() {
    return /\/v\/(?:tv|movie)\/season\/[a-f0-9]{32}/.test(location.pathname);
  }
  function scheduleTmdbCard(_view) {
    const href = location.href;
    if (_scheduledFor === href) return;
    const oneLevel = _isOneLevel();
    if (!oneLevel && !_isSeasonRoute()) return;
    _scheduledFor = href;
    if (oneLevel) _armSeriesPanel();
    _fetch(false);
  }
  function removeTmdbCard() {
    const card = document.getElementById(CARD_ID);
    if (card && card.parentNode) card.parentNode.removeChild(card);
    closeStillLightbox();
    _scheduledFor = null;
    _disarmSeriesPanel();
    _resetState();
  }

  // src/preload/plugins/embyWall/detail/epResolution.ts
  var PILL = "fnos-ep-res";
  var PILL_IMG = "fnos-ep-res-img";
  var HIDE = "fnos-res-native-hidden";
  var RETRY_DELAYS = [0, 350, 900, 1800, 3e3];
  var _scheduledFor2 = null;
  var _timers = [];
  function _clearTimers() {
    for (let i = 0; i < _timers.length; i++) clearTimeout(_timers[i]);
    _timers = [];
  }
  function _findBadgeImgs(card) {
    const thumb = card.firstElementChild;
    if (!thumb) return [];
    const imgs = thumb.querySelectorAll('img[src^="data:image/"]');
    const out = [];
    for (let i = 0; i < imgs.length; i++) out.push(imgs[i]);
    return out;
  }
  function _findTitleP(card) {
    const links = card.querySelectorAll("a");
    for (let i = 0; i < links.length; i++) {
      const p = links[i].querySelector("p");
      if (p) return p;
    }
    return card.querySelector("p");
  }
  function _decorate(card) {
    if (card.querySelector("." + PILL)) return false;
    const badges = _findBadgeImgs(card);
    if (!badges.length) return false;
    const titleP = _findTitleP(card);
    if (!titleP) return false;
    const pill = document.createElement("span");
    pill.className = PILL;
    const holders = [];
    for (let i = 0; i < badges.length; i++) {
      const src = badges[i].getAttribute("src") || "";
      if (!src) continue;
      const img = document.createElement("img");
      img.className = PILL_IMG;
      img.src = src;
      img.alt = badges[i].getAttribute("alt") || "";
      pill.appendChild(img);
      const holder = badges[i].parentElement;
      if (holder && holder !== card) holders.push(holder);
    }
    if (!pill.children.length) return false;
    titleP.appendChild(pill);
    for (let i = 0; i < holders.length; i++) holders[i].classList.add(HIDE);
    return true;
  }
  function _run() {
    const view = findActiveDetailView();
    if (!view) return 0;
    const cards = view.querySelectorAll('[data-id="details"]');
    let n = 0;
    for (let i = 0; i < cards.length; i++) if (_decorate(cards[i])) n++;
    return n;
  }
  function scheduleEpResolution() {
    const href = location.href;
    if (_scheduledFor2 === href) return;
    _scheduledFor2 = href;
    _clearTimers();
    for (let i = 0; i < RETRY_DELAYS.length; i++) {
      _timers.push(window.setTimeout(() => {
        if (_scheduledFor2 !== location.href) return;
        const n = _run();
        if (n) dlog("beautify: \u6E05\u6670\u5EA6\u6807\u8BC6\u6CE8\u5165 " + n + " \u5F20\u9009\u96C6\u5361");
      }, RETRY_DELAYS[i]));
    }
  }
  function removeEpResolution() {
    _clearTimers();
    _scheduledFor2 = null;
    const pills = document.querySelectorAll("." + PILL);
    for (let i = 0; i < pills.length; i++) {
      const p = pills[i];
      if (p.parentNode) p.parentNode.removeChild(p);
    }
    const hidden = document.querySelectorAll("." + HIDE);
    for (let i = 0; i < hidden.length; i++) hidden[i].classList.remove(HIDE);
  }
  function epResolutionDiag() {
    const view = findActiveDetailView();
    if (!view) return { error: "\u6D3B\u8DC3\u8BE6\u60C5\u89C6\u56FE\u672A\u627E\u5230(.trim-ui__cache-outlet--exclude)" };
    const cards = view.querySelectorAll('[data-id="details"]');
    const box = (el) => {
      if (!el) return null;
      const r = el.getBoundingClientRect();
      return { w: Math.round(r.width), h: Math.round(r.height) };
    };
    return {
      href: location.pathname,
      beautify: document.body.classList.contains("fnos-beautify"),
      cardCount: cards.length,
      pillCount: document.querySelectorAll("." + PILL).length,
      hiddenCount: document.querySelectorAll("." + HIDE).length,
      cards: Array.from(cards).slice(0, 3).map((card) => {
        const thumb = card.firstElementChild;
        const badges = _findBadgeImgs(card);
        const titleP = _findTitleP(card);
        return {
          cardBox: box(card),
          thumbNode: thumb ? thumb.tagName + "." + String(thumb.className).slice(0, 80) : null,
          thumbBox: box(thumb),
          thumbAspect: thumb ? getComputedStyle(thumb).aspectRatio : null,
          thumbImgs: thumb ? Array.from(thumb.querySelectorAll("img")).map((im) => ({
            src: String(im.getAttribute("src") || "").slice(0, 30),
            cls: String(im.className).slice(0, 45),
            box: box(im)
          })) : null,
          badgeCount: badges.length,
          badgeHolders: badges.map((b) => b.parentElement ? b.parentElement.tagName + "." + String(b.parentElement.className).slice(0, 60) : null),
          titleText: titleP ? (titleP.textContent || "").trim().slice(0, 30) : null,
          titleClasses: titleP ? String(titleP.className).slice(0, 70) : null,
          hasPill: !!card.querySelector("." + PILL)
        };
      })
    };
  }

  // src/preload/plugins/embyWall/detail/heroTint.ts
  var TINT_VAR = "--fnos-hero-tint";
  var BRIGHT_ATTR = "data-fntv-hero-bright";
  var BRIGHT_LUM = 0.5;
  var SAMPLE = 32;
  var L_CAP = 0.2;
  var _cacheSrc = null;
  var _cacheTint = null;
  var _cacheLum = null;
  var _pendingImg = null;
  function rgb2hsl(r, g, b) {
    const R = r / 255, G = g / 255, B = b / 255;
    const mx = Math.max(R, G, B), mn = Math.min(R, G, B);
    const l = (mx + mn) / 2;
    const d = mx - mn;
    if (d === 0) return [0, 0, l];
    const s = d / (1 - Math.abs(2 * l - 1));
    let h;
    if (mx === R) h = (G - B) / d % 6;
    else if (mx === G) h = (B - R) / d + 2;
    else h = (R - G) / d + 4;
    h *= 60;
    if (h < 0) h += 360;
    return [h, s, l];
  }
  function hsl2rgb(h, s, l) {
    const c = (1 - Math.abs(2 * l - 1)) * s;
    const x = c * (1 - Math.abs(h / 60 % 2 - 1));
    const m = l - c / 2;
    let rp = 0, gp = 0, bp = 0;
    if (h < 60) {
      rp = c;
      gp = x;
    } else if (h < 120) {
      rp = x;
      gp = c;
    } else if (h < 180) {
      gp = c;
      bp = x;
    } else if (h < 240) {
      gp = x;
      bp = c;
    } else if (h < 300) {
      rp = x;
      bp = c;
    } else {
      rp = c;
      bp = x;
    }
    return [Math.round((rp + m) * 255), Math.round((gp + m) * 255), Math.round((bp + m) * 255)];
  }
  function tintFromImage(img) {
    const cv = document.createElement("canvas");
    cv.width = SAMPLE;
    cv.height = SAMPLE;
    const cx = cv.getContext("2d", { willReadFrequently: true });
    if (!cx) return null;
    try {
      cx.drawImage(img, 0, 0, SAMPLE, SAMPLE);
    } catch (_) {
      return null;
    }
    let data;
    try {
      data = cx.getImageData(0, 0, SAMPLE, SAMPLE).data;
    } catch (_) {
      return null;
    }
    const buckets = /* @__PURE__ */ new Map();
    let used = 0;
    let lumSum = 0;
    for (let i = 0; i < data.length; i += 4) {
      if (data[i + 3] < 16) continue;
      used++;
      const r = data[i], g = data[i + 1], b = data[i + 2];
      lumSum += (0.299 * r + 0.587 * g + 0.114 * b) / 255;
      const k = r >> 4 << 8 | g >> 4 << 4 | b >> 4;
      let e = buckets.get(k);
      if (!e) {
        e = { n: 0, r: 0, g: 0, b: 0 };
        buckets.set(k, e);
      }
      e.n++;
      e.r += r;
      e.g += g;
      e.b += b;
    }
    if (!used) return null;
    let best;
    for (const e of Array.from(buckets.values())) if (!best || e.n > best.n) best = e;
    if (!best) return null;
    const [h, s, l] = rgb2hsl(best.r / best.n, best.g / best.n, best.b / best.n);
    const tint = l <= L_CAP ? hsl2rgb(h, s, l) : hsl2rgb(h, s, L_CAP);
    return { tint: tint[0] + "," + tint[1] + "," + tint[2], lum: lumSum / used };
  }
  function applyHeroTint(hero) {
    const img = findHeroBackdropImg(hero);
    if (!img) return;
    const src = img.currentSrc || img.src || "";
    if (!src) return;
    if (_cacheSrc === src && _cacheTint) {
      document.body.style.setProperty(TINT_VAR, _cacheTint);
      if (_cacheLum !== null) document.body.setAttribute(BRIGHT_ATTR, _cacheLum >= BRIGHT_LUM ? "1" : "0");
      return;
    }
    if (!img.complete || !img.naturalWidth) {
      if (_pendingImg === img) return;
      _pendingImg = img;
      img.addEventListener("load", () => {
        _pendingImg = null;
        const v = findActiveDetailView();
        if (!v || findDetailHero(v) !== hero) return;
        if (!document.body.classList.contains("fnos-beautify")) return;
        applyHeroTint(hero);
      }, { once: true });
      return;
    }
    const res = tintFromImage(img);
    if (!res) return;
    _cacheSrc = src;
    _cacheTint = res.tint;
    _cacheLum = res.lum;
    document.body.style.setProperty(TINT_VAR, res.tint);
    document.body.setAttribute(BRIGHT_ATTR, res.lum >= BRIGHT_LUM ? "1" : "0");
    dlog("beautify: hero tint=" + res.tint + " lum=" + res.lum.toFixed(2) + " src=" + src.slice(-28));
  }
  function clearHeroTint() {
    document.body.style.removeProperty(TINT_VAR);
    document.body.removeAttribute(BRIGHT_ATTR);
    _pendingImg = null;
  }

  // src/preload/plugins/embyWall/detail/veil.ts
  var VEIL_ID = "fnos-page-veil";
  var HOLD_MAX_MS = 900;
  var FADE_MS = 260;
  var RELEASE_MS = 300;
  var _veil = null;
  var _holdTimer = 0;
  function getVeil() {
    if (_veil && document.body.contains(_veil)) return _veil;
    const v = document.createElement("div");
    v.id = VEIL_ID;
    v.style.cssText = `position:fixed;top:32px;left:0;right:0;bottom:0;z-index:9000;pointer-events:none;opacity:0;background:var(--fnos-ui-veil);transition:opacity ${FADE_MS}ms ease;border-radius:0 0 16px 16px;overflow:hidden;`;
    document.body.appendChild(v);
    _veil = v;
    return v;
  }
  function runPageTransition(holdForBeautify) {
    if (document.documentElement.classList.contains("fnos-perf")) return;
    clearTimeout(_holdTimer);
    const v = getVeil();
    v.style.transition = "none";
    v.style.opacity = "0.82";
    void v.offsetWidth;
    if (holdForBeautify) {
      _holdTimer = window.setTimeout(releaseNavVeil, HOLD_MAX_MS);
    } else {
      v.style.transition = `opacity ${FADE_MS}ms ease`;
      requestAnimationFrame(() => {
        v.style.opacity = "0";
      });
    }
  }
  function releaseNavVeil() {
    clearTimeout(_holdTimer);
    const v = _veil && document.body.contains(_veil) ? _veil : null;
    if (!v) return;
    const cur = parseFloat(v.style.opacity || "0");
    if (cur <= 0) return;
    v.style.transition = `opacity ${RELEASE_MS}ms ease`;
    requestAnimationFrame(() => {
      v.style.opacity = "0";
    });
  }

  // src/preload/plugins/embyWall/detail/immersive.ts
  var OBS_MAX_LIFE = 4e3;
  var BACKDROP_REFRESH_DELAY = 700;
  var _obs = null;
  var _rafId = 0;
  var _obsBornAt = 0;
  var _settledHref = null;
  var _backdropRefreshTimer = 0;
  var _deferredApply = false;
  function _disconnectObs() {
    if (_obs) {
      _obs.disconnect();
      _obs = null;
    }
    if (_rafId) {
      cancelAnimationFrame(_rafId);
      _rafId = 0;
    }
  }
  function _apply(view, hero) {
    injectBeautifyStyle();
    document.body.classList.add("fnos-beautify");
    injectBackdrop(hero);
    applyHeroTint(hero);
    hideInstantLayer();
    releaseNavVeil();
    cacheHeroImages(location.href, hero);
    scheduleTmdbCard(view);
    scheduleEpResolution();
    _settledHref = location.href;
    S.detailGlassInited = true;
    _disconnectObs();
    clearTimeout(_backdropRefreshTimer);
    _backdropRefreshTimer = window.setTimeout(() => {
      if (_settledHref !== location.href) return;
      const v = findActiveDetailView();
      const h = v && findDetailHero(v);
      if (h) {
        injectBackdrop(h);
        applyHeroTint(h);
      }
    }, BACKDROP_REFRESH_DELAY);
    dlog("beautify: \u5957\u7528\u5B8C\u6210 href=" + location.pathname);
  }
  function _trySettle() {
    if (!isDetailPage()) return false;
    const view = findActiveDetailView();
    if (!view) return false;
    const hero = findDetailHero(view);
    if (!hero) return false;
    _apply(view, hero);
    return true;
  }
  function _softReset() {
    _disconnectObs();
    clearTimeout(_backdropRefreshTimer);
    _settledHref = null;
    clearInstantLayer();
    clearHeroTint();
    removeTmdbCard();
    removeEpResolution();
  }
  function _armObserver() {
    if (_obs) return;
    _obsBornAt = Date.now();
    const check = () => {
      _rafId = 0;
      if (_trySettle()) return;
      if (Date.now() - _obsBornAt > OBS_MAX_LIFE) {
        dlog("beautify: observer \u8D85 " + OBS_MAX_LIFE + "ms \u672A\u89C1 hero, \u81EA\u65AD(\u4E0B\u6B21\u5BFC\u822A\u91CD\u8BD5)");
        _disconnectObs();
      }
    };
    _obs = new MutationObserver(() => {
      if (_rafId) return;
      _rafId = requestAnimationFrame(check);
    });
    _obs.observe(document.body, { childList: true, subtree: true });
  }
  function applyDetailBeautify() {
    if (!document.body) {
      if (_deferredApply) return;
      _deferredApply = true;
      const rerun = () => {
        _deferredApply = false;
        applyDetailBeautify();
      };
      if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", rerun, { once: true });
      else window.setTimeout(rerun, 0);
      return;
    }
    if (S.detailBoxless || !isDetailPage()) {
      teardownDetailBeautify();
      return;
    }
    if (_settledHref === location.href && document.body.classList.contains("fnos-beautify")) {
      releaseNavVeil();
      return;
    }
    if (_settledHref !== location.href) _softReset();
    if (_trySettle()) return;
    showInstantLayer(location.href);
    _armObserver();
  }
  function teardownDetailBeautify() {
    _disconnectObs();
    clearTimeout(_backdropRefreshTimer);
    _settledHref = null;
    S.detailGlassInited = false;
    if (!document.body) return;
    document.body.classList.remove("fnos-beautify");
    removeBackdrop();
    clearHeroTint();
    removeTmdbCard();
    removeEpResolution();
    clearInstantLayer();
    releaseNavVeil();
  }

  // src/preload/plugins/embyWall/modals/patch.ts
  var _patchApplyModal = null;
  var _patchApplyProgHandler = null;
  function fntvCenterText(text, size, color, extra = "") {
    const d = document.createElement("div");
    d.textContent = text;
    d.style.cssText = `font-size:${size};color:${color};${extra}`;
    return d;
  }
  function fntvActionRow(actions) {
    const row = document.createElement("div");
    row.style.cssText = "display:flex;gap:8px;";
    for (const a of actions) {
      const b = document.createElement("button");
      b.type = "button";
      b.textContent = a.label;
      b.style.cssText = "flex:1;padding:9px 0;border-radius:9px;font-size:13px;font-weight:700;cursor:pointer;" + (a.primary ? "background:var(--fnos-ui-pill-bg)!important;color:var(--fnos-ui-pill-text);border:1px solid var(--fnos-ui-pill-border);" : "background:var(--fnos-ui-input-bg);color:var(--fnos-ui-text);border:1px solid var(--fnos-ui-border);");
      b.addEventListener("click", (e) => {
        e.stopPropagation();
        a.onClick();
      });
      row.appendChild(b);
    }
    return row;
  }
  function fntvSpinner() {
    const s = document.createElement("div");
    s.style.cssText = "width:30px;height:30px;margin:2px auto 0;border-radius:50%;border:3px solid var(--fnos-ui-border);border-top-color:var(--fnos-ui-pill-bg);animation:fnosPatchSpin .8s linear infinite;";
    return s;
  }
  function fntvOpenPatchApplyPopup(autoApply) {
    if (!_patchApplyModal) {
      if (!document.getElementById("fntv-patch-kf")) {
        const st = document.createElement("style");
        st.id = "fntv-patch-kf";
        st.textContent = "@keyframes fnosPatchSpin{to{transform:rotate(360deg)}}@keyframes fnosPatchIndet{0%{margin-left:0}50%{margin-left:55%}100%{margin-left:0}}";
        document.head.appendChild(st);
      }
      const modal = document.createElement("div");
      modal.id = "fntv-patch-apply-popup";
      modal.setAttribute("data-fnos-ui", "1");
      modal.style.cssText = "position:fixed;z-index:2147483706;inset:0;display:none;align-items:center;justify-content:center;background:rgba(0,0,0,.5);";
      modal.addEventListener("click", (e) => {
        if (e.target === modal && modal.getAttribute("data-closable") === "1") fntvClosePatchApplyPopup();
      });
      const card = document.createElement("div");
      card.style.cssText = "width:340px;border-radius:16px;padding:22px;color:var(--fnos-ui-text);background:var(--fnos-ui-panel-bg)!important;border:1px solid var(--fnos-ui-border-outer);box-shadow:0 18px 50px rgba(80,60,120,.28),0 4px 16px rgba(80,60,120,.14);backdrop-filter:blur(30px) saturate(150%);-webkit-backdrop-filter:blur(30px) saturate(150%);text-align:center;";
      const body = document.createElement("div");
      body.id = "fntv-patch-apply-body";
      card.appendChild(body);
      modal.appendChild(card);
      document.body.appendChild(modal);
      _patchApplyModal = modal;
    }
    _patchApplyModal.style.display = "flex";
    _patchApplyModal.setAttribute("data-closable", "1");
    fntvRenderPatchApply("checking", null);
    ipcRenderer.invoke("settings:check-patch").then((info) => {
      if (info && info.hasUpdate) {
        if (autoApply) fntvStartPatchApply();
        else fntvRenderPatchApply("available", info);
      } else {
        fntvRenderPatchApply("uptodate", info);
      }
    }).catch((err) => {
      fntvRenderPatchApply("error", { message: "\u68C0\u67E5\u5931\u8D25: " + (err && err.message || err) });
    });
  }
  function fntvClosePatchApplyPopup() {
    if (_patchApplyModal) {
      _patchApplyModal.remove();
      _patchApplyModal = null;
    }
    if (_patchApplyProgHandler) {
      ipcRenderer.removeListener("settings:patch-progress", _patchApplyProgHandler);
      _patchApplyProgHandler = null;
    }
  }
  function fntvRenderPatchApply(state, info) {
    const modal = _patchApplyModal;
    if (!modal) return;
    const body = modal.querySelector("#fntv-patch-apply-body");
    if (!body) return;
    const closable = state === "checking" || state === "available" || state === "uptodate" || state === "error";
    modal.setAttribute("data-closable", closable ? "1" : "0");
    body.innerHTML = "";
    const version = info && info.version ? info.version : "";
    const curVer = info && info.currentVersion ? info.currentVersion : "";
    if (state === "checking") {
      body.appendChild(fntvSpinner());
      body.appendChild(fntvCenterText("\u6B63\u5728\u68C0\u67E5\u66F4\u65B0\u2026", "14px", "var(--fnos-ui-text)", "margin-top:14px;font-weight:600;"));
      return;
    }
    if (state === "available") {
      body.appendChild(fntvCenterText("\u{1F525} \u53D1\u73B0\u65B0\u70ED\u8865\u4E01", "16px", "var(--fnos-ui-pill-text)", "font-weight:800;margin-bottom:10px;"));
      const chip = document.createElement("div");
      chip.textContent = "v" + version;
      chip.style.cssText = "display:inline-block;padding:5px 14px;border-radius:20px;font-size:15px;font-weight:800;background:var(--fnos-ui-pill-bg)!important;color:var(--fnos-ui-pill-text);border:1px solid var(--fnos-ui-pill-border);margin-bottom:8px;";
      body.appendChild(chip);
      body.appendChild(fntvCenterText(curVer ? `\u5F53\u524D\u5DF2\u5E94\u7528\uFF1A${curVer}` : "\u5F53\u524D\u672A\u5E94\u7528\u4EFB\u4F55\u70ED\u8865\u4E01", "11.5px", "var(--fnos-ui-muted)", "opacity:.8;margin-bottom:16px;"));
      body.appendChild(fntvActionRow([
        { label: "\u7A0D\u540E", primary: false, onClick: () => fntvClosePatchApplyPopup() },
        { label: "\u7ACB\u5373\u5E94\u7528", primary: true, onClick: () => fntvStartPatchApply() }
      ]));
      return;
    }
    if (state === "uptodate") {
      body.appendChild(fntvCenterText("\u2713", "26px", "var(--fnos-ui-accent)", "font-weight:800;margin-bottom:6px;"));
      body.appendChild(fntvCenterText("\u5DF2\u662F\u6700\u65B0\u70ED\u8865\u4E01", "15px", "var(--fnos-ui-text)", "font-weight:700;margin-bottom:6px;"));
      body.appendChild(fntvCenterText(curVer ? `\u5F53\u524D\u7248\u672C\uFF1Av${curVer}` : info && info.message || "", "11.5px", "var(--fnos-ui-muted)", "opacity:.8;margin-bottom:16px;"));
      body.appendChild(fntvActionRow([{ label: "\u5173\u95ED", primary: true, onClick: () => fntvClosePatchApplyPopup() }]));
      return;
    }
    if (state === "error") {
      body.appendChild(fntvCenterText("\u26A0", "24px", "#ff7a7a", "font-weight:800;margin-bottom:6px;"));
      body.appendChild(fntvCenterText("\u51FA\u9519\u4E86", "15px", "var(--fnos-ui-text)", "font-weight:700;margin-bottom:8px;"));
      body.appendChild(fntvCenterText(info && info.message || "\u672A\u77E5\u9519\u8BEF", "12px", "var(--fnos-ui-muted)", "opacity:.85;line-height:1.6;margin-bottom:16px;word-break:break-word;"));
      body.appendChild(fntvActionRow([{ label: "\u5173\u95ED", primary: true, onClick: () => fntvClosePatchApplyPopup() }]));
      return;
    }
    if (state === "downloading" || state === "applying" || state === "restarting") {
      const pct = info && typeof info.percent === "number" ? info.percent : -1;
      const restarting = state === "restarting";
      const track = document.createElement("div");
      track.style.cssText = "height:8px;border-radius:6px;background:var(--fnos-ui-input-bg);overflow:hidden;margin:6px 0 8px;";
      const fill = document.createElement("div");
      const indeterminate = pct < 0 && !restarting;
      fill.style.cssText = "height:100%;border-radius:6px;transition:width .25s;background:var(--fnos-ui-pill-bg)!important;" + (restarting ? "width:100%;" : indeterminate ? "width:40%;animation:fnosPatchIndet 1.1s infinite ease-in-out;" : `width:${pct}%;`);
      track.appendChild(fill);
      body.appendChild(track);
      const pctText = state === "downloading" ? pct >= 0 ? `\u6B63\u5728\u4E0B\u8F7D\u2026 ${pct}%` : "\u6B63\u5728\u4E0B\u8F7D\u2026" : state === "applying" ? "\u6B63\u5728\u5E94\u7528\u8865\u4E01\u2026" : "\u2713 \u5DF2\u5E94\u7528\uFF0C\u6B63\u5728\u91CD\u542F\u5E94\u7528\u2026";
      body.appendChild(fntvCenterText(pctText, "13px", restarting ? "var(--fnos-ui-accent)" : "var(--fnos-ui-text)", "font-weight:600;margin-bottom:4px;"));
      if (indeterminate || pct >= 0) {
        const sub = document.createElement("div");
        sub.style.cssText = "font-size:10.5px;color:var(--fnos-ui-muted);opacity:.7;";
        if (info && info.total && info.total > 0) {
          const fmt2 = (n) => (n / 1024).toFixed(0) + " KB";
          sub.textContent = `${fmt2(info.loaded || 0)} / ${fmt2(info.total)}`;
        } else {
          sub.textContent = state === "applying" ? "\u6B63\u5728\u5199\u5165\u8865\u4E01\u6587\u4EF6\u2026" : restarting ? "\u5373\u5C06\u91CD\u542F\u5E94\u7528\u4F7F\u8865\u4E01\u751F\u6548" : "\u4E0B\u8F7D\u4E2D\uFF0C\u8BF7\u7A0D\u5019\u2026";
        }
        body.appendChild(sub);
      }
      if (state === "applying" || state === "restarting") {
        body.appendChild(fntvCenterText("\u5E94\u7528\u5373\u5C06\u91CD\u542F / \u91CD\u8F7D\u2026", "11px", "var(--fnos-ui-muted)", "opacity:.7;margin-top:6px;"));
      }
      return;
    }
  }
  function fntvStartPatchApply() {
    fntvRenderPatchApply("downloading", { percent: 0, message: "\u6B63\u5728\u4E0B\u8F7D\u2026" });
    _patchApplyProgHandler = (_e, p) => {
      if (!p) return;
      if (p.phase === "downloading" || p.phase === "applying") {
        fntvRenderPatchApply(p.phase, p);
      } else if (p.phase === "done") {
        fntvRenderPatchApply("restarting", p);
      } else if (p.phase === "error") {
        fntvRenderPatchApply("error", { message: p.message || "\u5E94\u7528\u5931\u8D25" });
      }
    };
    ipcRenderer.on("settings:patch-progress", _patchApplyProgHandler);
    ipcRenderer.invoke("settings:apply-patch").then((res) => {
      if (_patchApplyProgHandler) {
        ipcRenderer.removeListener("settings:patch-progress", _patchApplyProgHandler);
        _patchApplyProgHandler = null;
      }
      if (res && res.ok) {
        fntvRenderPatchApply("restarting", res);
      } else {
        fntvRenderPatchApply("error", { message: res && res.message || "\u5E94\u7528\u5931\u8D25" });
      }
    }).catch((err) => {
      if (_patchApplyProgHandler) {
        ipcRenderer.removeListener("settings:patch-progress", _patchApplyProgHandler);
        _patchApplyProgHandler = null;
      }
      fntvRenderPatchApply("error", { message: "\u5E94\u7528\u5931\u8D25: " + (err && err.message || err) });
    });
  }
  function whenRootReady(fn) {
    if (document.documentElement) {
      fn();
      return;
    }
    if (document.readyState === "loading") {
      document.addEventListener("DOMContentLoaded", () => {
        fn();
      }, { once: true });
    } else {
      window.setTimeout(() => {
        fn();
      }, 0);
    }
  }
  try {
    ipcRenderer.invoke("settings:get").then((s) => {
      if (s && typeof s.detailBoxless === "boolean") {
        S.detailBoxless = s.detailBoxless;
      }
      applyDetailBeautify();
      if (s && typeof s.wheelHScroll === "boolean") {
        S.wheelHScrollEnabled = s.wheelHScroll;
      }
      if (s && typeof s.carouselLogoEnabled === "boolean") {
        S.carouselLogoEnabled = s.carouselLogoEnabled;
      }
      wheelToScroll();
      if (s && (s.hotSource === "tmdb" || s.hotSource === "douban")) S.hotSource = s.hotSource;
      if (s && typeof s.perfModeEnabled === "boolean") {
        S.perfModeEnabled = s.perfModeEnabled;
        try {
          localStorage.setItem("fntv-perf-mode", s.perfModeEnabled ? "1" : "0");
        } catch (_) {
        }
        const perf = s.perfModeEnabled;
        whenRootReady(() => {
          const had = document.documentElement.classList.contains("fnos-perf");
          if (had !== perf) {
            document.documentElement.classList.toggle("fnos-perf", perf);
            try {
              window.dispatchEvent(new CustomEvent("fntv:perf-change", { detail: { on: perf } }));
            } catch (_) {
            }
          }
        });
      }
      if (s && s.loginBg) whenRootReady(() => applyLoginBgVar(s.loginBg));
    });
  } catch (e) {
  }

  // src/preload/plugins/embyWall/nav/inject.ts
  init_electron();
  function injectNativeReturnButton() {
    if (document.getElementById("fnos-native-return")) return;
    const btn = document.createElement("button");
    btn.id = "fnos-native-return";
    btn.type = "button";
    btn.textContent = "\u21A9 \u8FD4\u56DE\u5F71\u89C6";
    btn.setAttribute("data-fnos-ui", "1");
    btn.style.cssText = "position:fixed;left:20px;bottom:30px;z-index:2147483647;padding:9px 16px;border-radius:12px;cursor:pointer;background:rgba(40,30,60,.92);color:#fff;font-size:13px;font-weight:600;border:1px solid rgba(255,255,255,.28);box-shadow:0 6px 20px rgba(0,0,0,.35);";
    btn.addEventListener("click", (e) => {
      e.stopPropagation();
      try {
        sessionStorage.removeItem("fntv-system-intent");
      } catch (_) {
      }
      ipcRenderer.send("fntv:exit-system-page");
    });
    document.body.appendChild(btn);
    setInterval(() => {
      if (!document.getElementById("fnos-native-return") && document.body) {
        document.body.appendChild(btn);
      }
    }, 3e3);
  }
  function injectExternalPlayButton() {
    if (document.getElementById("fnos-ext-play")) return;
    const panel = document.createElement("div");
    panel.id = "fnos-ext-play-panel";
    panel.style.cssText = "position:fixed;right:20px;bottom:80px;z-index:2147483647;width:260px;padding:12px;border-radius:14px;background:rgba(30,24,44,.94);color:#fff;font-size:12px;box-shadow:0 8px 28px rgba(0,0,0,.45);border:1px solid rgba(255,255,255,.2);display:none;backdrop-filter:blur(14px);-webkit-backdrop-filter:blur(14px);";
    panel.innerHTML = '<div style="font-weight:700;margin-bottom:8px;">\u5916\u90E8\u64AD\u653E\u5668\u6253\u5F00</div><div style="margin-bottom:8px;">\u64AD\u653E\u5668\uFF1A<label style="margin-right:10px;cursor:pointer;"><input type="radio" name="ext-player" value="mpv" checked> MPV</label><label style="cursor:pointer;"><input type="radio" name="ext-player" value="potplayer"> PotPlayer</label></div><div style="margin-bottom:6px;color:rgba(255,255,255,.7);">\u76F4\u94FE URL</div><input id="ext-url" type="text" placeholder="https://.../xxx.mp4" style="width:100%;box-sizing:border-box;height:30px;margin-bottom:8px;border-radius:7px;border:1px solid rgba(255,255,255,.25);background:rgba(0,0,0,.3);color:#fff;padding:0 8px;"><button id="ext-open-url" style="width:100%;height:30px;margin-bottom:10px;border-radius:7px;border:none;cursor:pointer;background:#6c5ce7;color:#fff;font-weight:600;">\u7528\u64AD\u653E\u5668\u6253\u5F00\u76F4\u94FE</button><div style="margin-bottom:6px;color:rgba(255,255,255,.7);">\u672C\u5730\u6587\u4EF6</div><input id="ext-file" type="file" accept="video/*" style="width:100%;margin-bottom:8px;color:#fff;"><button id="ext-open-file" style="width:100%;height:30px;border-radius:7px;border:none;cursor:pointer;background:#00b894;color:#fff;font-weight:600;">\u7528\u64AD\u653E\u5668\u6253\u5F00\u672C\u5730\u6587\u4EF6</button>';
    const toggle = document.createElement("button");
    toggle.id = "fnos-ext-play";
    toggle.type = "button";
    toggle.textContent = "\u{1F3AC} \u5916\u90E8\u64AD\u653E";
    toggle.style.cssText = "position:fixed;right:20px;bottom:30px;z-index:2147483647;padding:9px 14px;border-radius:12px;cursor:pointer;background:rgba(40,30,60,.92);color:#fff;font-size:13px;font-weight:600;border:1px solid rgba(255,255,255,.28);box-shadow:0 6px 20px rgba(0,0,0,.35);";
    toggle.addEventListener("click", (e) => {
      e.stopPropagation();
      panel.style.display = panel.style.display === "none" ? "block" : "none";
    });
    panel.querySelector("#ext-open-url").addEventListener("click", (e) => {
      var _a;
      e.stopPropagation();
      const url = panel.querySelector("#ext-url").value.trim();
      const player = (_a = panel.querySelector("input[name=ext-player]:checked")) == null ? void 0 : _a.value;
      if (!url) {
        alert("\u8BF7\u5148\u7C98\u8D34\u89C6\u9891\u76F4\u94FE");
        return;
      }
      ipcRenderer.send("external-play", { kind: "url", url, player });
      panel.style.display = "none";
    });
    panel.querySelector("#ext-open-file").addEventListener("click", (e) => {
      var _a;
      e.stopPropagation();
      const fileInput = panel.querySelector("#ext-file");
      const f = fileInput.files && fileInput.files[0];
      if (!f) {
        alert("\u8BF7\u5148\u9009\u62E9\u672C\u5730\u89C6\u9891\u6587\u4EF6");
        return;
      }
      const player = (_a = panel.querySelector("input[name=ext-player]:checked")) == null ? void 0 : _a.value;
      const p = f.path;
      if (!p) {
        alert("\u65E0\u6CD5\u8BFB\u53D6\u672C\u5730\u6587\u4EF6\u8DEF\u5F84");
        return;
      }
      ipcRenderer.send("external-play", { kind: "file", path: p, player });
      panel.style.display = "none";
    });
    panel.addEventListener("click", (e) => e.stopPropagation());
    document.addEventListener("click", () => {
      if (panel.style.display === "block") panel.style.display = "none";
    });
    document.body.appendChild(panel);
    document.body.appendChild(toggle);
    setInterval(() => {
      if (!document.getElementById("fnos-ext-play") && document.body) {
        document.body.appendChild(panel);
        document.body.appendChild(toggle);
      }
    }, 3e3);
  }
  function injectVideoPreviewExternalPlay() {
    if (document.getElementById("fnos-video-preview-hook")) return;
    const marker = document.createElement("div");
    marker.id = "fnos-video-preview-hook";
    marker.style.display = "none";
    document.body.appendChild(marker);
    const frozen = /* @__PURE__ */ new WeakSet();
    function freezeVideo(video) {
      if (!video || frozen.has(video)) return;
      frozen.add(video);
      try {
        video.pause();
      } catch (_) {
      }
      const block = (e) => {
        e.preventDefault();
        e.stopImmediatePropagation();
        try {
          video.pause();
        } catch (_) {
        }
      };
      video.addEventListener("play", block, true);
      video.__fntvBlock = block;
    }
    function unfreezeVideo(video) {
      if (!video) return;
      const block = video.__fntvBlock;
      if (block) {
        video.removeEventListener("play", block, true);
        video.__fntvBlock = null;
      }
      frozen.delete(video);
      try {
        video.play().catch(() => {
        });
      } catch (_) {
      }
    }
    function launchExternal(modal) {
      const video = modal.querySelector("video");
      const rawUrl = (video == null ? void 0 : video.currentSrc) || (video == null ? void 0 : video.src) || "";
      const titleEl = modal.querySelector(".trim-ui__app-layout--header-title span");
      const title = ((titleEl == null ? void 0 : titleEl.textContent) || "fnOS \u89C6\u9891").trim();
      const m = rawUrl.match(/\/v\/api\/v1\/media\/range\/([a-f0-9]{32})/i);
      if (m) {
        log("[\u89C6\u9891\u9884\u89C8\u5916\u653E] \u8D70 fnOS \u64AD\u653E\u94FE\u8DEF:", title, m[1]);
        ipcRenderer.send("external-play", { kind: "fnos", id: m[1], title });
        setTimeout(() => {
          const closeBtn = modal.querySelector(".app-layout-header-close");
          if (closeBtn) closeBtn.click();
          else modal.style.display = "none";
        }, 200);
        return;
      }
      let url = rawUrl;
      if (url && url.startsWith("/")) url = location.origin + url;
      if (!url || !/^https?:\/\//i.test(url)) {
        log("[\u89C6\u9891\u9884\u89C8\u5916\u653E] \u672A\u53D6\u5230\u6709\u6548\u76F4\u94FE:", url);
        alert("\u672A\u80FD\u83B7\u53D6\u89C6\u9891\u76F4\u94FE\uFF0C\u65E0\u6CD5\u5916\u90E8\u6253\u5F00");
        return;
      }
      log("[\u89C6\u9891\u9884\u89C8\u5916\u653E] \u5916\u90E8\u6253\u5F00:", title, url);
      ipcRenderer.send("external-play", { kind: "url", url, title });
      setTimeout(() => {
        const closeBtn = modal.querySelector(".app-layout-header-close");
        if (closeBtn) closeBtn.click();
        else modal.style.display = "none";
      }, 200);
    }
    function showChoiceDialog(modal) {
      if (modal.dataset.fntvChoice === "1") return;
      modal.dataset.fntvChoice = "1";
      const video = modal.querySelector("video");
      const overlay = document.createElement("div");
      overlay.className = "fntv-choice-dialog";
      overlay.style.cssText = "position:fixed;inset:0;z-index:10020;display:flex;align-items:center;justify-content:center;background:rgba(0,0,0,0.45);";
      const card = document.createElement("div");
      card.style.cssText = "min-width:300px;max-width:90vw;padding:20px 22px;border-radius:14px;background:var(--semi-color-bg-1,#fff);box-shadow:0 8px 30px rgba(0,0,0,0.25);color:var(--semi-color-text-0);";
      card.innerHTML = '<div style="font-weight:600;font-size:15px;margin-bottom:4px;">\u9009\u62E9\u64AD\u653E\u65B9\u5F0F</div><div style="opacity:0.7;font-size:12px;margin-bottom:14px;">\u8981\u5982\u4F55\u64AD\u653E\u6B64\u89C6\u9891\uFF1F</div>';
      const mkBtn = (label, primary, onClick) => {
        const b = document.createElement("button");
        b.textContent = label;
        b.style.cssText = "display:block;width:100%;margin-top:10px;padding:10px 14px;border:0;border-radius:10px;cursor:pointer;font-size:14px;font-weight:600;" + (primary ? "background:var(--semi-color-primary,#3370ff);color:#fff;" : "background:var(--semi-color-fill-0,#f0f0f0);color:var(--semi-color-text-0);");
        b.onmouseenter = () => {
          b.style.opacity = "0.85";
        };
        b.onmouseleave = () => {
          b.style.opacity = "1";
        };
        b.onclick = onClick;
        return b;
      };
      const closeDialog = () => {
        overlay.remove();
      };
      const playNative = () => {
        unfreezeVideo(video);
      };
      card.appendChild(mkBtn("\u{1F3AC} \u5916\u7F6E\u64AD\u653E\u5668 (PotPlayer / MPV)", true, () => {
        closeDialog();
        launchExternal(modal);
      }));
      card.appendChild(mkBtn("\u25B6 \u98DE\u725B\u539F\u751F\u64AD\u653E", false, () => {
        closeDialog();
        playNative();
      }));
      overlay.appendChild(card);
      overlay.addEventListener("click", (e) => {
        if (e.target === overlay) {
          closeDialog();
          playNative();
        }
      });
      overlay.addEventListener("mousedown", (e) => e.stopPropagation());
      document.body.appendChild(overlay);
      log("[\u89C6\u9891\u9884\u89C8\u5916\u653E] \u5DF2\u5F39\u51FA\u64AD\u653E\u65B9\u5F0F\u9009\u62E9\u5F39\u7A97");
    }
    function ensureButton(modal) {
      if (modal.querySelector(".fntv-ext-open")) return;
      const closeBtn = modal.querySelector(".app-layout-header-close");
      const headerBtns = closeBtn == null ? void 0 : closeBtn.parentElement;
      if (!headerBtns) return;
      const btn = document.createElement("div");
      btn.className = "fntv-ext-open flex h-full items-center px-[15px] cursor-pointer hover:!bg-[var(--semi-color-fill-0)] active:!bg-[var(--semi-color-fill-0)]";
      btn.style.cssText = "font-weight:600;font-size:13px;white-space:nowrap;user-select:none;color:var(--semi-color-text-0);";
      btn.textContent = "\u{1F3AC} \u5916\u90E8\u6253\u5F00";
      btn.title = "\u7528 PotPlayer / MPV \u6253\u5F00\u6B64\u89C6\u9891";
      btn.addEventListener("click", (e) => {
        e.stopPropagation();
        launchExternal(modal);
      });
      btn.addEventListener("mousedown", (e) => e.stopPropagation());
      headerBtns.insertBefore(btn, headerBtns.firstChild);
    }
    const handleModal = (modal) => {
      if (modal.dataset.fntvChoice === "1") return;
      if (modal.querySelector("video")) {
        freezeVideo(modal.querySelector("video"));
        showChoiceDialog(modal);
        ensureButton(modal);
      }
    };
    const observer = new MutationObserver(() => {
      document.querySelectorAll(".trim-ui__app-layout--window").forEach((m) => handleModal(m));
    });
    observer.observe(document.body, { childList: true, subtree: true });
    document.querySelectorAll(".trim-ui__app-layout--window").forEach((m) => handleModal(m));
    const mpvBtnInjected = () => {
      try {
        const video = document.querySelector('video[src*="/v/api/v1/media/range/"], xgplayer video');
        if (!video || !video.offsetParent) return;
        if (video.closest(".trim-ui__app-layout--window")) return;
        const bar = document.querySelector("xg-right-grid");
        if (!bar || bar.querySelector(".fntv-playerbar-mpv")) return;
        const btn = document.createElement("div");
        btn.className = "fntv-playerbar-mpv";
        btn.style.cssText = "display:flex;align-items:center;justify-content:center;padding:0 12px;cursor:pointer;color:var(--semi-color-text-1,#e8e8ee);font-size:13px;font-weight:600;white-space:nowrap;user-select:none";
        btn.textContent = "\u{1F3AC} MPV";
        btn.title = "\u7528 MPV \u64AD\u653E\u5668\u6253\u5F00\u6B64\u89C6\u9891";
        btn.addEventListener("click", (e) => {
          e.stopPropagation();
          const path = (location.pathname || "").replace(/\/+$/, "");
          const m = path.match(/\/v\/(?:movie|tv|video|other)\/(?:season\/|episode\/)?([a-f0-9]{32})/i);
          if (!m) {
            alert("\u672A\u80FD\u4ECE\u5F53\u524D\u9875\u9762\u63D0\u53D6\u89C6\u9891 ID(URL=" + path + ")");
            return;
          }
          const itemGuid = m[1];
          log("[\u64AD\u653E\u9875 MPV] \u6253\u5F00 item:", itemGuid);
          ipcRenderer.send("play-movie", { id: itemGuid, token: "", sourceIndex: 0, player: "mpv" });
        });
        bar.appendChild(btn);
        log("[\u64AD\u653E\u9875 MPV] \u63A7\u5236\u680F\u6309\u94AE\u5DF2\u6CE8\u5165");
      } catch (e) {
      }
    };
    const mpvObs = new MutationObserver(mpvBtnInjected);
    mpvObs.observe(document.body, { childList: true, subtree: true });
    mpvBtnInjected();
    log("[\u89C6\u9891\u9884\u89C8\u5916\u653E] \u5DF2\u6CE8\u5165(\u81EA\u52A8\u5F39\u7A97\u9009\u62E9 + \u6807\u9898\u680F\u5916\u90E8\u6253\u5F00\u6309\u94AE)");
  }

  // src/preload/plugins/embyWall/detail/epBackfill.ts
  init_electron();
  var BTN_ID = "fnos-epfix-btn";
  var ANCHOR_MARK = "data-fnos-epfix-anchor";
  var RETRY_DELAYS2 = [0, 400, 1e3, 2e3, 3400, 5e3];
  var CONCURRENCY = 4;
  function seasonGuid() {
    const m = location.pathname.match(/\/v\/tv\/season\/([a-f0-9]{32})/);
    return m ? m[1] : null;
  }
  var CJK_RE = /[\u3040-\u30ff\u3400-\u4dbf\u4e00-\u9fff\uf900-\ufaff]/;
  function hasCJK(s) {
    return CJK_RE.test(s || "");
  }
  function isPlaceholderTitle(s) {
    return /^(第\s*\d+\s*[集话話期]|episode\s*\d+|#\d+)$/i.test((s || "").trim());
  }
  function decideField(cur, zh, en, placeholder) {
    const zhOk = !!(zh && zh.trim() && !(placeholder && placeholder(zh)));
    const enOk = !!(en && en.trim() && !(placeholder && placeholder(en)));
    const best = zhOk && hasCJK(zh) ? zh : enOk ? en : zhOk ? zh : "";
    const curT = (cur || "").trim();
    if (!best.trim()) return null;
    if (!curT) return best;
    if (!hasCJK(curT) && hasCJK(best)) return best;
    return null;
  }
  function numOrNull(v) {
    if (typeof v === "number" && !isNaN(v)) return v;
    if (typeof v === "string" && /^\d+$/.test(v.trim())) return parseInt(v.trim(), 10);
    return null;
  }
  function cnNumToInt2(s) {
    const map = { \u96F6: 0, \u4E00: 1, \u4E8C: 2, \u4E09: 3, \u56DB: 4, \u4E94: 5, \u516D: 6, \u4E03: 7, \u516B: 8, \u4E5D: 9 };
    if (/^\d+$/.test(s)) return parseInt(s, 10);
    if (s === "\u5341") return 10;
    const m1 = s.match(/^十([一二三四五六七八九])$/);
    if (m1) return 10 + map[m1[1]];
    const m2 = s.match(/^([一二三四五六七八九])十([一二三四五六七八九])?$/);
    if (m2) return map[m2[1]] * 10 + (m2[2] ? map[m2[2]] : 0);
    return NaN;
  }
  function findSeasonNumberDom() {
    const view = findActiveDetailView();
    if (!view) return null;
    const hero = view.querySelector(DETAIL_HERO_SEL);
    if (!hero) return null;
    const leaves = hero.querySelectorAll("*");
    const limit = Math.min(leaves.length, 1500);
    for (let i = 0; i < limit; i++) {
      const e = leaves[i];
      if (e.children.length !== 0) continue;
      const t2 = (e.textContent || "").trim();
      const m = t2.match(/^第\s*([0-9一二三四五六七八九十]+)\s*季$/) || t2.match(/^Season\s*(\d{1,3})$/i);
      if (m) {
        const n = /^\d+$/.test(m[1]) ? parseInt(m[1], 10) : cnNumToInt2(m[1]);
        if (!isNaN(n)) return n;
      }
    }
    return null;
  }
  function fnNonce2() {
    return String(Math.floor(Math.random() * 9e5) + 1e5);
  }
  async function fnosPost(origin, path, body) {
    const authx = await ipcRenderer.invoke("fnos-gen-authx", path, body).catch(() => "");
    const resp = await fetch(origin + path, {
      method: "POST",
      credentials: "include",
      headers: { "Content-Type": "application/json", ...authx ? { Authx: authx } : {} },
      body: JSON.stringify(body)
    });
    if (!resp.ok) {
      dlog("[epBackfill] POST " + path + " HTTP " + resp.status);
      return null;
    }
    const j = await resp.json().catch(() => null);
    if (!j || j.code !== 0) {
      dlog("[epBackfill] POST " + path + " \u4E1A\u52A1\u5931\u8D25 " + JSON.stringify(j).substring(0, 160));
      return null;
    }
    return j.data || null;
  }
  async function fnosEpisodeList(origin, seasonGuid2) {
    var _a;
    const data = await fnosPost(origin, "/v/api/v1/item/list", {
      parent_guid: seasonGuid2,
      exclude_folder: 1,
      sort_column: "sort_title",
      sort_type: "ASC",
      nonce: fnNonce2()
    });
    const list = data && Array.isArray(data.list) ? data.list : [];
    const out = [];
    for (const it of list) {
      if (!it || !it.guid) continue;
      if (String(it.type || "").toLowerCase() !== "episode") continue;
      out.push({ guid: String(it.guid), index: numOrNull((_a = it.index_number) != null ? _a : it.index) });
    }
    return out;
  }
  function episodeGuidsFromDom() {
    const view = findActiveDetailView();
    if (!view) return [];
    const out = [];
    const seen = /* @__PURE__ */ new Set();
    const links = view.querySelectorAll('a[href*="/v/tv/episode/"]');
    for (let i = 0; i < links.length; i++) {
      const m = (links[i].getAttribute("href") || "").match(/\/v\/tv\/episode\/([a-f0-9]{32})/);
      if (!m || seen.has(m[1])) continue;
      seen.add(m[1]);
      out.push({ guid: m[1], index: null });
    }
    return out;
  }
  async function fnosSaveEditDetail(origin, body) {
    const data = await fnosPost(origin, "/v/api/v1/item/saveEditDetail", body);
    return data !== null;
  }
  function setBtn(btn, text, title) {
    btn.textContent = text;
    if (title !== void 0) btn.setAttribute("title", title);
  }
  function makeBtn() {
    const btn = document.createElement("button");
    btn.type = "button";
    btn.id = BTN_ID;
    btn.textContent = "\u27F3 \u8865\u5168\u96C6\u4FE1\u606F";
    btn.setAttribute("title", "\u4ECE TMDB \u62C9\u53D6\u672C\u5B63\u6BCF\u96C6\u7684\u6807\u9898/\u7B80\u4ECB\uFF0C\u56DE\u586B\u5230\u98DE\u725B\uFF08\u4E2D\u6587 > \u82F1\u6587 > \u65E0\u6570\u636E\uFF09");
    btn.style.cssText = "display:inline-flex;align-items:center;margin-left:9px;padding:3px 10px;border-radius:999px;font-size:11.5px;font-weight:600;cursor:pointer;vertical-align:middle;letter-spacing:.3px;background:var(--fnos-ui-btn-bg,rgba(90,120,200,.12));color:var(--fnos-ui-accent,#6d7ff2);border:none;transition:background .15s,color .15s;flex-shrink:0;";
    btn.addEventListener("mouseenter", () => {
      btn.style.background = "var(--fnos-ui-btn-hover,rgba(109,127,242,.32))";
    });
    btn.addEventListener("mouseleave", () => {
      btn.style.background = "var(--fnos-ui-btn-bg,rgba(90,120,200,.12))";
    });
    btn.addEventListener("click", (e) => {
      e.preventDefault();
      e.stopPropagation();
      void runBackfill(btn);
    });
    return btn;
  }
  function findSelectHeading() {
    const view = findActiveDetailView();
    if (!view) return null;
    const nodes = view.querySelectorAll("strong,b,h1,h2,h3,h4,p,span,div,em");
    let prefixHit = null;
    const limit = Math.min(nodes.length, 2500);
    for (let i = 0; i < limit; i++) {
      const el = nodes[i];
      if (el.children.length !== 0) continue;
      if (el.querySelector("#" + BTN_ID)) continue;
      const t2 = (el.textContent || "").trim();
      if (t2 === "\u9009\u96C6") {
        const r = el.getBoundingClientRect();
        if (r.width > 0 && r.height > 0) return el;
      } else if (!prefixHit && /^选集/.test(t2) && t2.length <= 8) {
        const r = el.getBoundingClientRect();
        if (r.width > 0 && r.height > 0) prefixHit = el;
      }
    }
    return prefixHit;
  }
  function ensureEpFixButton() {
    if (!seasonGuid()) {
      removeEpFixButton();
      return;
    }
    const existing = document.getElementById(BTN_ID);
    if (existing && existing.isConnected) return;
    const anchor = findSelectHeading();
    if (!anchor) return;
    anchor.appendChild(makeBtn());
    anchor.setAttribute(ANCHOR_MARK, "1");
    dlog("[epBackfill] \u6309\u94AE\u5DF2\u6302\u8F7D " + location.pathname);
  }
  function removeEpFixButton() {
    const b = document.getElementById(BTN_ID);
    if (b && b.parentNode) b.parentNode.removeChild(b);
  }
  function patchEpisodeCard(epGuid, title, overview) {
    const view = findActiveDetailView();
    if (!view) return;
    const link = view.querySelector('a[href="/v/tv/episode/' + epGuid + '"]');
    if (!link) return;
    const card = link.closest('[data-id="details"]');
    if (!card) return;
    const titleP = link.querySelector("p") || card.querySelector("p");
    if (titleP && title !== null) {
      const tn = titleP.firstChild;
      if (tn && tn.nodeType === Node.TEXT_NODE) {
        if (tn.nodeValue !== title) tn.nodeValue = title;
      } else {
        titleP.insertBefore(document.createTextNode(title), titleP.firstChild);
      }
    }
    if (overview !== null) {
      const ps = Array.from(card.querySelectorAll("p")).filter((p) => p !== titleP);
      const ovP = ps.length ? ps[ps.length - 1] : null;
      if (ovP && ovP.children.length === 0) {
        const tn = ovP.firstChild;
        if (tn && tn.nodeType === Node.TEXT_NODE) {
          if (tn.nodeValue !== overview) tn.nodeValue = overview;
        } else if (!ovP.firstChild) {
          ovP.textContent = overview;
        }
      }
    }
  }
  var _running = false;
  var _retryTimers = [];
  async function runBackfill(btn) {
    var _a, _b, _c;
    const guid = seasonGuid();
    if (!guid || _running) return;
    _running = true;
    const origin = location.origin;
    const stats = { filled: 0, upgraded: 0, unchanged: 0, failed: 0, unmatched: 0, total: 0 };
    const tick = () => {
      const done = stats.filled + stats.upgraded + stats.unchanged + stats.failed + stats.unmatched;
      if (btn.isConnected) setBtn(btn, "\u23F3 \u8865\u5168\u4E2D " + done + "/" + stats.total);
    };
    try {
      const data = await fnosGetEditDetail(origin, guid);
      if (!data) throw new Error("\u8BFB\u53D6\u5B63\u4FE1\u606F\u5931\u8D25\uFF08getEditDetail\uFF09");
      const tmdbId = extractTmdbId(data) || "";
      const title = String(data.title || data.name || "").trim();
      const seasonNumber = (_c = numOrNull((_b = (_a = data.index_number) != null ? _a : data.index) != null ? _b : data.season_number)) != null ? _c : findSeasonNumberDom();
      if (seasonNumber === null) throw new Error("\u65E0\u6CD5\u786E\u5B9A\u5B63\u53F7\uFF08\u9875\u9762\u4E0E\u5143\u6570\u636E\u90FD\u6CA1\u6709\uFF09");
      if (!tmdbId && !title) throw new Error("\u65E0 TMDB id \u4E14\u65E0\u6807\u9898\uFF0C\u65E0\u6CD5\u5339\u914D");
      setBtn(btn, "\u23F3 \u83B7\u53D6 TMDB\u2026");
      const r = await ipcRenderer.invoke("tmdb:season-episodes", {
        tmdbId: tmdbId || void 0,
        title: title || void 0,
        seasonNumber
      });
      if (!r || !r.ok || !r.data || !Array.isArray(r.data.episodes)) {
        throw new Error(r && r.error || "TMDB \u83B7\u53D6\u5931\u8D25");
      }
      const tmdbByNum = /* @__PURE__ */ new Map();
      for (const e of r.data.episodes) tmdbByNum.set(e.episodeNumber, e);
      let episodes = await fnosEpisodeList(origin, guid).catch(() => []);
      if (!episodes.length) episodes = episodeGuidsFromDom();
      if (!episodes.length) throw new Error("\u672A\u679A\u4E3E\u5230\u672C\u5B63\u4EFB\u4F55\u96C6\uFF08item/list \u4E0E DOM \u90FD\u4E3A\u7A7A\uFF09");
      stats.total = episodes.length;
      let idx = 0;
      const worker = async () => {
        var _a2, _b2, _c2, _d, _e, _f;
        while (idx < episodes.length) {
          const ep = episodes[idx++];
          try {
            const ed = await fnosGetEditDetail(origin, ep.guid);
            if (!ed) {
              stats.failed++;
              tick();
              continue;
            }
            const num = (_b2 = numOrNull((_a2 = ed.index_number) != null ? _a2 : ed.index)) != null ? _b2 : ep.index;
            const t2 = num !== null ? tmdbByNum.get(num) : void 0;
            if (!t2) {
              stats.unmatched++;
              tick();
              continue;
            }
            const titleKey = "title" in ed ? "title" : "name" in ed ? "name" : "title";
            const ovKey = "overview" in ed ? "overview" : "description" in ed ? "description" : "overview";
            const curTitle = String((_c2 = ed[titleKey]) != null ? _c2 : "");
            const curOv = String((_d = ed[ovKey]) != null ? _d : "");
            const newTitle = decideField(curTitle, t2.nameZh, t2.nameEn, isPlaceholderTitle);
            const newOv = decideField(curOv, t2.overviewZh, t2.overviewEn);
            if (newTitle === null && newOv === null) {
              stats.unchanged++;
              tick();
              continue;
            }
            const body = { ...ed, nonce: fnNonce2() };
            if (!body.guid && !body.item_guid) body.guid = ep.guid;
            let titleChanged = false, ovChanged = false;
            if (newTitle !== null) {
              body[titleKey] = newTitle;
              body.title_locked = true;
              titleChanged = true;
            }
            if (newOv !== null) {
              body[ovKey] = newOv;
              body.overview_locked = true;
              ovChanged = true;
            }
            const saved = await fnosSaveEditDetail(origin, body);
            if (!saved) {
              stats.failed++;
              tick();
              continue;
            }
            const vf = await fnosGetEditDetail(origin, ep.guid);
            const vTitle = String(vf ? (_e = vf[titleKey]) != null ? _e : "" : "");
            const vOv = String(vf ? (_f = vf[ovKey]) != null ? _f : "" : "");
            const titleOk = !titleChanged || vTitle.trim() === newTitle.trim();
            const ovOk = !ovChanged || vOv.trim() === newOv.trim();
            if (!titleOk || !ovOk) {
              stats.failed++;
              tick();
              continue;
            }
            if (titleChanged && hasCJK(newTitle)) stats.filled++;
            else if (titleChanged) stats.upgraded++;
            if (ovChanged && hasCJK(newOv)) stats.filled++;
            else if (ovChanged) stats.upgraded++;
            patchEpisodeCard(ep.guid, titleChanged ? newTitle : null, ovChanged ? newOv : null);
            tick();
          } catch (e) {
            stats.failed++;
            dlog("[epBackfill] \u5355\u96C6\u5931\u8D25 " + ep.guid + " " + String(e).substring(0, 100));
            tick();
          }
        }
      };
      await Promise.all(Array.from({ length: Math.min(CONCURRENCY, episodes.length) }, worker));
      const done = stats.filled + stats.upgraded;
      if (stats.failed) {
        setBtn(btn, "\u26A0 \u8865\u5168 " + done + " \xB7 \u5931\u8D25 " + stats.failed, "\u90E8\u5206\u96C6\u5199\u5165\u5931\u8D25\uFF0C\u8BE6\u89C1\u65E5\u5FD7\uFF1B\u53EF\u518D\u70B9\u4E00\u6B21\u91CD\u8BD5\u3002");
      } else if (done) {
        setBtn(btn, "\u2713 \u5DF2\u8865\u5168 " + stats.filled + " \xB7 \u515C\u5E95 " + stats.upgraded, "\u6807\u9898/\u7B80\u4ECB\u5DF2\u5199\u56DE\u98DE\u725B\u5143\u6570\u636E\u3002");
      } else if (stats.unmatched) {
        setBtn(btn, "\u26A0 " + stats.unmatched + " \u96C6\u672A\u5339\u914D", "TMDB \u4E0A\u4E5F\u7F3A\u8FD9\u4E9B\u96C6\u7684\u6570\u636E\u6216\u96C6\u53F7\u5BF9\u4E0D\u4E0A\u3002");
      } else {
        setBtn(btn, "\u2713 \u6570\u636E\u5DF2\u6700\u65B0", "\u6BCF\u96C6\u6807\u9898/\u7B80\u4ECB\u90FD\u4E0E TMDB \u4E00\u81F4\uFF0C\u65E0\u9700\u8865\u5168\u3002");
      }
      log("[epBackfill] \u5B8C\u6210 S" + seasonNumber + " total=" + stats.total + " filled=" + stats.filled + " fallback=" + stats.upgraded + " unchanged=" + stats.unchanged + " unmatched=" + stats.unmatched + " failed=" + stats.failed);
    } catch (e) {
      const msg = String(e && e.message || e).substring(0, 80);
      log("[epBackfill] \u5931\u8D25: " + msg);
      if (btn.isConnected) {
        setBtn(btn, "\u26A0 " + msg, msg);
        btn.style.color = "var(--fnos-ui-warn,#b06a3a)";
        window.setTimeout(() => {
          if (btn.isConnected) {
            btn.style.color = "";
            setBtn(btn, "\u27F3 \u8865\u5168\u96C6\u4FE1\u606F");
          }
        }, 5e3);
      }
      _running = false;
      return;
    }
    window.setTimeout(() => {
      _running = false;
      if (btn.isConnected) setBtn(btn, "\u27F3 \u8865\u5168\u96C6\u4FE1\u606F");
    }, 4e3);
  }
  function scheduleEpBackfill() {
    for (let i = 0; i < _retryTimers.length; i++) clearTimeout(_retryTimers[i]);
    _retryTimers = [];
    if (!seasonGuid()) {
      removeEpFixButton();
      return;
    }
    for (let i = 0; i < RETRY_DELAYS2.length; i++) {
      _retryTimers.push(window.setTimeout(() => {
        if (!seasonGuid()) return;
        ensureEpFixButton();
      }, RETRY_DELAYS2[i]));
    }
  }

  // src/preload/plugins/embyWall/carousel/bootCover.ts
  var STYLE_ID3 = "fntv-boot-style";
  var HIDE_ID = "fntv-boot-hide";
  var COVER_ID = "fntv-boot-cover";
  var POLL_MS = 150;
  var HARD_LIFT_MS = 12e3;
  var FADE_MS2 = 260;
  var _armed = false;
  var _poll = 0;
  var isHome = () => {
    const p = location.pathname;
    return p === "/v" || p === "/v/";
  };
  function ensureStyle() {
    if (document.getElementById(STYLE_ID3)) return;
    const st = document.createElement("style");
    st.id = STYLE_ID3;
    st.textContent = `
@keyframes fntv-boot-shimmer{0%{transform:translateX(-120%)}100%{transform:translateX(120%)}}
#${COVER_ID}{position:fixed;inset:0;z-index:9000;pointer-events:none;opacity:1;transition:opacity ${FADE_MS2}ms ease}
#${COVER_ID} .bc-skel{position:relative;overflow:hidden;background:rgba(148,156,178,.14);border-radius:10px}
#${COVER_ID} .bc-skel::after{content:'';position:absolute;inset:0;background:linear-gradient(90deg,transparent,rgba(255,255,255,.65),transparent);transform:translateX(-120%);animation:fntv-boot-shimmer 1.5s infinite}
html.dark #${COVER_ID} .bc-skel{background:rgba(255,255,255,.10)}
html.dark #${COVER_ID} .bc-skel::after{background:linear-gradient(90deg,transparent,rgba(255,255,255,.16),transparent)}
#${COVER_ID} .bc-wrap{position:absolute;inset:0;padding:76px 44px 40px;display:flex;flex-direction:column;gap:22px;box-sizing:border-box}
#${COVER_ID} .bc-nav{flex:0 0 auto;display:flex;align-items:center;gap:14px;height:40px}
#${COVER_ID} .bc-nav .bc-burger{width:26px;height:26px;border-radius:8px}
#${COVER_ID} .bc-nav .bc-title{width:64px;height:18px;border-radius:9px}
#${COVER_ID} .bc-nav .bc-spacer{flex:1}
#${COVER_ID} .bc-nav .bc-ico{width:36px;height:36px;border-radius:50%}
#${COVER_ID} .bc-hero{flex:0 0 auto;width:100%;aspect-ratio:16/9;max-height:calc(100vh - 380px);border-radius:24px}
#${COVER_ID} .bc-row{flex:0 0 auto;display:flex;gap:16px}
#${COVER_ID} .bc-row .bc-card{flex:1;height:132px;border-radius:14px}
`;
    (document.head || document.documentElement).appendChild(st);
  }
  function buildCover() {
    const cover = document.createElement("div");
    cover.id = COVER_ID;
    const wrap = document.createElement("div");
    wrap.className = "bc-wrap";
    const nav = document.createElement("div");
    nav.className = "bc-nav";
    ["bc-burger", "bc-title"].forEach((c) => {
      const d = document.createElement("div");
      d.className = "bc-skel " + c;
      nav.appendChild(d);
    });
    const spacer = document.createElement("div");
    spacer.className = "bc-spacer";
    nav.appendChild(spacer);
    for (let i = 0; i < 3; i++) {
      const d = document.createElement("div");
      d.className = "bc-skel bc-ico";
      nav.appendChild(d);
    }
    wrap.appendChild(nav);
    const hero = document.createElement("div");
    hero.className = "bc-skel bc-hero";
    wrap.appendChild(hero);
    const row = document.createElement("div");
    row.className = "bc-row";
    for (let i = 0; i < 6; i++) {
      const d = document.createElement("div");
      d.className = "bc-skel bc-card";
      row.appendChild(d);
    }
    wrap.appendChild(row);
    cover.appendChild(wrap);
    return cover;
  }
  function lift(reason) {
    if (!_armed) return;
    _armed = false;
    clearInterval(_poll);
    const hide = document.getElementById(HIDE_ID);
    if (hide && hide.parentNode) hide.parentNode.removeChild(hide);
    const c = document.getElementById(COVER_ID);
    if (c) {
      c.style.opacity = "0";
      window.setTimeout(() => {
        if (c.parentNode) c.parentNode.removeChild(c);
      }, FADE_MS2 + 80);
    }
    clog("[lc-1084] boot cover lifted:", reason);
  }
  function armBootCover() {
    if (_armed || !isHome()) return;
    _armed = true;
    ensureStyle();
    const hide = document.createElement("style");
    hide.id = HIDE_ID;
    hide.textContent = "body>#root{visibility:hidden}";
    (document.head || document.documentElement).appendChild(hide);
    (document.body || document.documentElement).appendChild(buildCover());
    const t0 = Date.now();
    _poll = window.setInterval(() => {
      if (!isHome()) {
        lift("left-home");
        return;
      }
      if (S.carouselInited) {
        lift("carousel-inited");
        return;
      }
      if (S.carouselLoadedButNone) {
        lift("loaded-but-none");
        return;
      }
      if (Date.now() - t0 > HARD_LIFT_MS) {
        lift("hard-timeout");
        return;
      }
    }, POLL_MS);
    clog("[lc-1084] boot cover armed (hide #root + skeleton overlay)");
  }

  // src/preload/plugins/embyWall.ts
  init_electron();

  // src/preload/core/i18n.ts
  var LS_KEY2 = "fntv-lang";
  var LANG_EVENT = "fntv:lang-changed";
  var EN = {
    // 自动连播卡（autoplayNext.ts）
    "UP NEXT": "UP NEXT",
    "\u5373\u5C06\u81EA\u52A8\u64AD\u653E": "Playing next soon",
    "\u672C\u96C6\u5269\u4F59 {n}s \xB7 \u5373\u5C06\u81EA\u52A8\u64AD\u653E\u4E0B\u4E00\u96C6": "Episode ends in {n}s \xB7 Next up soon",
    "{n} \u79D2\u540E\u81EA\u52A8\u64AD\u653E\u4E0B\u4E00\u96C6": "Auto-playing next in {n}s",
    "\u4E0B\u4E00\u96C6": "Next episode",
    "\u7ACB\u5373\u64AD\u653E": "Play now",
    "\u53D6\u6D88": "Cancel",
    "\u5173\u95ED\u81EA\u52A8\u8FDE\u64AD": "Turn off autoplay",
    // 跳过前情（skipInject.ts）
    "\u8DF3\u8FC7\u524D\u60C5 \u25B8": "Skip recap \u25B8",
    // 播放方式弹窗（playChoice.ts）
    "\u9009\u62E9\u64AD\u653E\u65B9\u5F0F": "Choose how to play",
    "\u539F\u751F\u64AD\u653E": "Native player",
    "MPV\u64AD\u653E": "Play with MPV",
    // 手柄提示（gamepadFocus.ts）
    "\u624B\u67C4\u5BFC\u822A\uFF1A\u6447\u6746/\u65B9\u5411\u952E\u79FB\u52A8 \xB7 A \u786E\u8BA4 \xB7 B \u8FD4\u56DE": "Gamepad: stick/d-pad to move \xB7 A to select \xB7 B to go back",
    // 设置面板语言行（embyWall.ts，提示语双语内联，此处供 en 场景保持一致）
    "\u5207\u6362\u540E\u81EA\u52A8\u5237\u65B0\u9875\u9762\u751F\u6548\uFF08\u4EC5\u5F71\u54CD Fntv-Plus \u6CE8\u5165\u7684\u754C\u9762\u6587\u6848\uFF09": "Reloads the page to apply (affects Fntv-Plus UI text only)",
    // a11y aria 标签（a11y.ts / embyWall.ts 关闭钮）
    "\u6700\u5C0F\u5316": "Minimize",
    "\u6700\u5927\u5316": "Maximize",
    "\u5173\u95ED": "Close",
    "\u5173\u95ED\u8BBE\u7F6E": "Close settings",
    // ── 设置面板：左侧分类导航 ──
    "\u901A\u7528": "General",
    "\u5916\u89C2": "Appearance",
    "\u64AD\u653E": "Playback",
    "\u5F39\u5E55": "Danmaku",
    "\u8D26\u53F7\u540C\u6B65": "Account sync",
    "\u7F51\u7EDC": "Network",
    "\u624B\u67C4": "Gamepad",
    "\u8BCA\u65AD\u4E0E\u65E5\u5FD7": "Diagnostics & logs",
    "\u5173\u4E8E": "About",
    // ── 设置面板：分组标题 ──
    "\u8C03\u8BD5\u65E5\u5FD7": "Debug log",
    "\u7F51\u7EDC\u4E0E\u4EE3\u7406": "Network & proxy",
    "\u754C\u9762\u4E0E\u6D4F\u89C8": "Interface & browsing",
    "\u66F4\u65B0\u4E0E\u7EF4\u62A4": "Updates & maintenance",
    "\u64AD\u653E\u5668": "Player",
    "\u9000\u51FA\u884C\u4E3A": "Exit behavior",
    "\u8BED\u8A00 / Language": "Language",
    "B\u7AD9\u5F39\u5E55": "Bilibili danmaku",
    "Bangumi \u767B\u5F55": "Bangumi login",
    "TMDB API Key": "TMDB API Key",
    "TMDB \u514D\u68AF\u5B50\u76F4\u8FDE\uFF08\u5B9E\u9A8C\uFF09": "TMDB direct access (experimental)",
    "\u8C46\u74E3\u540C\u6B65": "Douban sync",
    "Trakt \u540C\u6B65": "Trakt sync",
    "\u5F39\u5F39play": "dandanplay",
    "\u81EA\u5EFA\u5F39\u5E55\u63A5\u53E3\uFF08danmu_api\uFF09": "Self-hosted danmaku API (danmu_api)",
    "\u5F39\u5E55\u5C4F\u853D\u4E0E\u6837\u5F0F": "Danmaku blocking & style",
    "\u63D2\u5E27\uFF08AI \u8865\u5E27\uFF09": "Frame interpolation (AI)",
    "\u6E32\u67D3\u753B\u8D28": "Render quality",
    "\u8BCA\u65AD\u4FE1\u606F": "Diagnostics",
    "\u8DF3\u8FC7\u7247\u5934\u7247\u5C3E": "Skip intro / outro",
    "\u624B\u67C4\u8BBE\u7F6E": "Gamepad settings",
    "\u4E3B\u9898\u4E0E\u5916\u89C2": "Theme & appearance",
    "\u7CFB\u7EDF\u684C\u9762": "System desktop",
    "\u81EA\u5B9A\u4E49\u4EE3\u7406": "Custom proxy",
    "\u8F6E\u64AD\u56FE Logo": "Carousel logo",
    // ── 设置面板：开关 ──
    "\u4E0B\u8F7D\u4EE3\u7406": "Download proxy",
    "\u9690\u85CF\u539F\u59CB\u64AD\u653E\u6309\u94AE": "Hide original play button",
    "NAS \u672C\u5730\u7F51\u76D8\u4EE3\u7406": "NAS local drive proxy",
    "\u9F20\u6807\u6EDA\u8F6E\u6A2A\u5411\u6EDA\u52A8": "Wheel horizontal scroll",
    "\u9ED8\u8BA4\u5F00\u542F\u63D2\u5E27\uFF08\u542F\u52A8\u5373\u751F\u6548\uFF09": "Interpolation on by default (at startup)",
    "\u542F\u7528\u8C46\u74E3\u540C\u6B65": "Enable Douban sync",
    "\u542F\u7528\u81EA\u5B9A\u4E49\u4EE3\u7406": "Enable custom proxy",
    "\u542F\u7528\u514D\u68AF\u5B50\u76F4\u8FDE": "Enable direct access (no proxy)",
    "\u542F\u7528 MPV B\u7AD9\u5F39\u5E55\u641C\u7D22": "Enable MPV Bilibili danmaku search",
    "\u542F\u7528 Bangumi \u96C6\u6570\u540C\u6B65": "Enable Bangumi episode sync",
    "\u81EA\u52A8\u8DF3\u8FC7\u7247\u5934\u7247\u5C3E": "Auto-skip intro / outro",
    "\u542F\u7528\u624B\u67C4\u63A7\u5236": "Enable gamepad control",
    "\u5B9E\u65F6\u540C\u6B65\u64AD\u653E\uFF08scrobble\uFF09": "Real-time scrobble",
    "\u8F6E\u64AD\u56FE\u6807\u9898\u66FF\u6362\u4E3A Logo": "Replace carousel title with logo",
    // ── 设置面板：按钮 ──
    "\u68C0\u67E5\u66F4\u65B0": "Check for updates",
    "\u5386\u53F2\u7248\u672C": "Version history",
    "\u5E94\u7528\u8865\u4E01": "Apply patch",
    "\u56DE\u6EDA\u8865\u4E01": "Roll back patch",
    "\u6D4B\u8BD5\u66F4\u65B0": "Test update",
    "\u7248\u53F7\u5207\u6362": "Switch version",
    "\u9009\u62E9\u6587\u4EF6": "Choose file",
    "\u6E05\u7A7A": "Clear",
    "ICC \u6821\u8272\uFF1A\u5F00": "ICC calibration: on",
    "\u81EA\u5B9A\u4E49\u767B\u5F55\u9875\u9762\u80CC\u666F\u56FE": "Custom login background",
    "\u626B\u7801\u767B\u5F55": "Scan to log in",
    "\u9000\u51FA\u767B\u5F55": "Log out",
    "\u4FDD\u5B58 Cookie": "Save Cookie",
    "\u4FDD\u5B58": "Save",
    "\u6E05\u9664": "Clear",
    "\u4ECE CheckTMDB \u66F4\u65B0 IP": "Update IP from CheckTMDB",
    "\u4FDD\u5B58\u51ED\u8BC1": "Save credentials",
    "\u6E05\u9664\u51ED\u8BC1": "Clear credentials",
    "\u8FDE\u63A5 Trakt": "Connect Trakt",
    "\u7ACB\u5373\u540C\u6B65\u89C2\u5F71\u8BB0\u5F55": "Sync watch history now",
    "\u65AD\u5F00\u8FDE\u63A5": "Disconnect",
    "\u6253\u5F00\u5F39\u5E55\u6587\u4EF6\u5939": "Open danmaku folder",
    "\u5237\u65B0": "Refresh",
    "\u590D\u5236": "Copy",
    "\u65E5\u5FD7\u6587\u4EF6": "Log file",
    "\u62A5\u9519\u65E5\u5FD7": "Error log",
    "\u5BFC\u51FA\u65E5\u5FD7\u6587\u4EF6": "Export log file",
    "MPV \u64AD\u653E\u5668\u65E5\u5FD7": "MPV player log",
    "\u68C0\u6D4B": "Detect",
    "\u6062\u590D\u9ED8\u8BA4": "Restore defaults",
    "\u91CD\u7F6E\u4E3A\u81EA\u52A8": "Reset to auto",
    "\u6D4B\u8BD5\u8FDE\u63A5": "Test connection",
    "\u5173\u95ED\u4EE3\u7406": "Disable proxy",
    "\u7ACB\u5373\u540C\u6B65\u5DF2\u89C2\u770B\u5217\u8868": "Sync watched list now",
    "\u91CD\u8BD5": "Retry",
    "\u7ACB\u5373\u5E94\u7528": "Apply now",
    "\u786E\u5B9A": "OK",
    // ── 设置面板：分段控件选项 ──
    "\u6D45\u8272": "Light",
    "\u6DF1\u8272": "Dark",
    "\u8DDF\u968F\u7CFB\u7EDF": "System",
    "\u76F4\u63A5\u9000\u51FA": "Quit",
    "\u6700\u5C0F\u5316\u5230\u6258\u76D8": "Minimize to tray",
    "\u6BCF\u6B21\u8BE2\u95EE": "Ask every time",
    "\u7AD6\u5411\u8F6E\u64AD": "Vertical",
    "\u6A2A\u5411\u8F6E\u64AD": "Horizontal",
    "\u5806\u53E0\u5207\u6362": "Stack",
    "\u7ACB\u4F53\u5806\u53E0": "3D stack",
    "\u9996\u9875\u8F6E\u64AD\u56FE\u6837\u5F0F": "Carousel style",
    "\u4E3B\u9898\u6A21\u5F0F": "Theme mode",
    // ── 弹幕屏蔽类型 ──
    "\u9876\u90E8\u5F39\u5E55": "Top",
    "\u5E95\u90E8\u5F39\u5E55": "Bottom",
    "\u6EDA\u52A8\u5F39\u5E55": "Scrolling",
    "\u9006\u5411\u5F39\u5E55": "Reverse",
    "\u9AD8\u7EA7\u5F39\u5E55": "Advanced",
    "\u5F69\u8272\u5F39\u5E55": "Colored",
    // ── 手柄按键选项 / 行 / 滑杆 ──
    "LB\uFF08\u5DE6\u80A9\u952E\uFF09": "LB (left bumper)",
    "RB\uFF08\u53F3\u80A9\u952E\uFF09": "RB (right bumper)",
    "LT\uFF08\u5DE6\u6273\u673A\uFF09": "LT (left trigger)",
    "RT\uFF08\u53F3\u6273\u673A\uFF09": "RT (right trigger)",
    "\u64AD\u653E / \u6682\u505C\uFF08\u9ED8\u8BA4 A\uFF09": "Play / pause (default A)",
    "\u5FEB\u9000 (5s)\uFF08\u9ED8\u8BA4 LB\uFF09": "Seek back 5s (default LB)",
    "\u5FEB\u8FDB (5s)\uFF08\u9ED8\u8BA4 RB\uFF09": "Seek forward 5s (default RB)",
    "\u500D\u901F -\uFF08\u9ED8\u8BA4 LT\uFF09": "Speed - (default LT)",
    "\u500D\u901F +\uFF08\u9ED8\u8BA4 RT\uFF09": "Speed + (default RT)",
    "\u4E0B\u4E00\u96C6\uFF08\u9ED8\u8BA4 Y\uFF09": "Next episode (default Y)",
    "\u8FD4\u56DE / \u5173\u95ED\uFF08\u9ED8\u8BA4 B\uFF09": "Back / close (default B)",
    "\u52FE\u9009 / \u5F00\u5173\uFF08\u9ED8\u8BA4 X\uFF09": "Select / toggle (default X)",
    "\u6447\u6746\u6B7B\u533A\uFF08\u5F52\u96F6\u9608\u503C\uFF09": "Stick deadzone",
    "\u65B9\u5411\u89E6\u53D1\u9608\u503C": "D-pad threshold",
    "\u957F\u6309\u8FDE\u8DF3\u5EF6\u8FDF (ms)": "Hold turbo delay (ms)",
    "\u8FDE\u8DF3\u95F4\u9694 (ms)": "Turbo interval (ms)",
    "\u9AD8\u7EA7\u8BBE\u7F6E\uFF08\u7075\u654F\u5EA6 / \u8FDE\u8DF3\uFF09": "Advanced (sensitivity / turbo)",
    "\u25B6 \u9AD8\u7EA7\u8BBE\u7F6E\uFF08\u7075\u654F\u5EA6 / \u8FDE\u8DF3\uFF09": "\u25B6 Advanced (sensitivity / turbo)",
    "\u64AD\u653E\u63A7\u5236\uFF08\u64AD\u653E\u4E2D\u751F\u6548\uFF09": "Playback controls (while playing)",
    "\u754C\u9762\u5BFC\u822A\uFF08\u672A\u64AD\u653E\u65F6\u751F\u6548\uFF09": "UI navigation (when not playing)",
    // ── 设置面板：标签 / 提示 / 状态 ──
    "\u2699 \u8BBE\u7F6E": "\u2699 Settings",
    "\u754C\u9762\u8BED\u8A00 / Interface language": "Interface language",
    "\u767B\u5F55\u9875\u80CC\u666F\u56FE": "Login page background",
    "MPV \u8DEF\u5F84\uFF08\u7559\u7A7A\u5219\u4F7F\u7528\u5E94\u7528\u5185\u7F6E\uFF09": "MPV path (leave empty to use bundled)",
    "PotPlayer \u8DEF\u5F84\uFF08\u7559\u7A7A\u5219\u4F7F\u7528\u5E94\u7528\u5185\u7F6E\uFF09": "PotPlayer path (leave empty to use bundled)",
    "\u5E94\u7528\u5185\u7F6E\uFF08\u5DF2\u968F\u5B89\u88C5\u5305\u5206\u53D1\uFF0C\u65E0\u9700\u672C\u673A\u5B89\u88C5\uFF09": "Bundled (shipped with the app, no local install needed)",
    "\u9ED8\u8BA4 MPV \u7740\u8272\u5668": "Default MPV shaders",
    "\u9ED8\u8BA4\u64AD\u653E\u5668\uFF08\u76F4\u63A5\u64AD\u653E\u65F6\u4F7F\u7528\uFF09": "Default player (used for direct play)",
    "\u89E3\u9501\u7801": "Unlock code",
    "\u8BF7\u8F93\u5165\u89E3\u9501\u7801": "Enter unlock code",
    "\u89E3\u9501\u4EE3\u7801\u9519\u8BEF\uFF0C\u8BF7\u91CD\u65B0\u8F93\u5165": "Wrong unlock code, try again",
    "\u89E3\u9501\u7801\u9A8C\u8BC1\u5931\u8D25\uFF0C\u8BF7\u91CD\u8BD5": "Unlock code verification failed, retry",
    "\u4F8B\u5982 9.9.9": "e.g. 9.9.9",
    "\u63D0\u4EA4\u4E2D\u2026": "Submitting\u2026",
    "\u{1F527} \u6D4B\u8BD5\u66F4\u65B0 / \u7248\u53F7\u5207\u6362\uFF1A\u5F00\u53D1\u8005\u6D4B\u8BD5\u901A\u9053\uFF0C\u9700\u89E3\u9501\u7801\uFF08\u666E\u901A\u7528\u6237\u65E0\u9700\u64CD\u4F5C\uFF09": "\u{1F527} Test update / version switch: developer channel, needs an unlock code (not for regular users)",
    "\u624B\u52A8\u7C98\u8D34 Cookie\uFF08B\u7AD9\u98CE\u63A7/\u626B\u7801\u5931\u6548\u65F6\u7528\uFF09": "Paste Cookie manually (when Bilibili QR / risk-control fails)",
    "\u7C98\u8D34\u6D4F\u89C8\u5668\u91CC B\u7AD9\u7684 Cookie \u5B57\u7B26\u4E32\uFF08\u542B SESSDATA \u7B49\uFF09": "Paste the Bilibili Cookie string from your browser (incl. SESSDATA)",
    "\u5F39\u5E55\u805A\u5408\u9608\u503C\uFF08\u5355\u89C6\u9891\u5F39\u5E55\u5C11\u4E8E\u6B64\u6570\u5219\u5408\u5E76\u591A\u4E2A\u6E90\uFF09": "Danmaku merge threshold (merge sources below this count)",
    "\u586B\u5165\u4F60\u7684 Bangumi Access Token \u4EE5\u542F\u7528 Bangumi \u5173\u8054\u529F\u80FD\u3002": "Enter your Bangumi Access Token to enable Bangumi features.",
    "\u7C98\u8D34 Bangumi Access Token": "Paste Bangumi Access Token",
    "\u540C\u6B65\u9608\u503C\uFF08\u64AD\u653E\u8FDB\u5EA6 %\uFF09": "Sync threshold (progress %)",
    "\u5DF2\u4FDD\u5B58 Token": "Token saved",
    "\u5DF2\u6E05\u9664 Token": "Token cleared",
    "\u4FDD\u5B58\u5931\u8D25": "Save failed",
    "\u6E05\u9664\u5931\u8D25": "Clear failed",
    "\u586B\u5165\u4F60\u7684 TMDB API Key\uFF08\u6216 v4 Read Access Token\uFF09\u4EE5\u542F\u7528\u300C\u70ED\u95E8\u5267\u66F4\u65B0\u300D\u4E2D\u7684 TMDB \u7535\u5F71/\u5267\u96C6\u6570\u636E\u6E90\u3002": 'Enter your TMDB API Key (or v4 Read Access Token) to enable TMDB movie/show sources in "Trending".',
    "\u7C98\u8D34 TMDB API Key / Read Access Token": "Paste TMDB API Key / Read Access Token",
    "\u5DF2\u4FDD\u5B58 TMDB Key": "TMDB Key saved",
    "\u5DF2\u6E05\u9664 TMDB Key": "TMDB Key cleared",
    "\u5F00\u542F\u540E\u7528\u56FA\u5B9A IP \u8986\u76D6 DNS \u89E3\u6790\uFF0C\u7ED5\u8FC7\u6C61\u67D3\u76F4\u8FDE TMDB\uFF08\u65E0\u9700\u68AF\u5B50\uFF09\u3002IP \u6765\u81EA CheckTMDB \u9879\u76EE\uFF0CCDN \u8FB9\u7F18\u8282\u70B9\u53EF\u80FD\u53D8\u52A8\uFF0C\u53EF\u70B9\u300C\u66F4\u65B0 IP\u300D\u62C9\u53D6\u6700\u65B0\uFF0C\u6216\u624B\u52A8\u586B\u5199\u3002": 'When on, a fixed IP overrides DNS to reach TMDB directly (no proxy). IPs come from CheckTMDB; edge nodes may change \u2014 click "Update IP" or fill manually.',
    "api IP\uFF08\u5982 65.8.20.79\uFF09": "api IP (e.g. 65.8.20.79)",
    "img IP\uFF08\u5982 65.8.20.8\uFF09": "img IP (e.g. 65.8.20.8)",
    "\u6B63\u5728\u4ECE CheckTMDB \u62C9\u53D6\u6700\u65B0 IP\u2026": "Fetching latest IP from CheckTMDB\u2026",
    "\u66F4\u65B0\u5931\u8D25": "Update failed",
    "\u9009\u62E9\u300C\u70ED\u95E8\u5267\u66F4\u65B0\u300D\u6D6E\u5C42\u7684\u6570\u636E\u6E90\u3002\u8C46\u74E3\u56FD\u5185\u76F4\u8FDE\u3001\u514D Key\u3001\u96F6\u914D\u7F6E\uFF1BTMDB \u6570\u636E\u66F4\u5168\u4F46\u9700 Key \u4E14\u53EF\u80FD\u88AB\u5899\uFF08\u9700\u514D\u68AF\u5B50\u76F4\u8FDE/\u4EE3\u7406\uFF09\u3002": 'Choose the data source for the "Trending" overlay. Douban works in China with no key; TMDB is richer but needs a key and may be blocked.',
    "\u2713 \u5DF2\u9009\u8C46\u74E3\uFF1A\u56FD\u5185\u76F4\u8FDE\u3001\u514D Key\u3001\u96F6\u914D\u7F6E\uFF0C\u65E0\u9700\u4EFB\u4F55\u989D\u5916\u8BBE\u7F6E\u3002\u300C\u70ED\u95E8\u5267\u66F4\u65B0\u300D\u6D6E\u5C42\u5C06\u5C55\u793A\u8C46\u74E3\u70ED\u95E8\u5F71\u89C6\u3002": '\u2713 Douban selected: direct in China, no key, zero config. "Trending" shows Douban picks.',
    "\u8BF7\u5728\u5F39\u51FA\u7684\u7A97\u53E3\u4E2D\u7528\u8C46\u74E3 App \u626B\u7801\u2026": "Scan the QR with the Douban app in the popup\u2026",
    "\u6253\u5F00\u767B\u5F55\u7A97\u53E3\u5931\u8D25": "Failed to open login window",
    "\u624B\u52A8\u7C98\u8D34 Cookie\uFF08\u8C46\u74E3\u98CE\u63A7/\u626B\u7801\u5931\u6548\u65F6\u7528\uFF09": "Paste Cookie manually (when Douban QR / risk-control fails)",
    "\u7C98\u8D34\u6D4F\u89C8\u5668\u91CC\u8C46\u74E3\u7684 Cookie \u5B57\u7B26\u4E32\uFF08\u542B dbcl2 \u7B49\uFF09": "Paste the Douban Cookie string from your browser (incl. dbcl2)",
    "\u5DF2\u89C2\u770B\u5217\u8868 \u2192 \u8C46\u74E3\u300C\u770B\u8FC7\u300D": 'Watched list \u2192 Douban "seen"',
    "\u8BFB\u53D6\u98DE\u725B\u300C\u5DF2\u89C2\u770B\u300D\u5217\u8868\uFF0C\u6279\u91CF\u6807\u8BB0\u5230\u8C46\u74E3\uFF08\u5DF2\u6807\u8BB0\u7684\u4F1A\u8DF3\u8FC7\uFF0C\u4E0D\u91CD\u590D\u6253\uFF09\u3002": 'Read the fnOS "watched" list and batch-mark to Douban (already-marked items are skipped).',
    "\u6B63\u5728\u626B\u63CF\u98DE\u725B\u300C\u5DF2\u89C2\u770B\u300D\u5217\u8868\u2026\uFF08\u9700\u52A0\u8F7D\u5217\u8868\u9875\uFF0C\u7EA6 10 \u79D2\uFF09": 'Scanning fnOS "watched" list\u2026 (loads the list page, ~10s)',
    "\u81EA\u52A8\u540C\u6B65\u95F4\u9694(\u5206\u949F, 0=\u5173\u95ED):": "Auto-sync interval (min, 0=off):",
    "\u628A\u89C2\u5F71\u8BB0\u5F55\uFF08\u770B\u5B8C\u7684\u7535\u5F71 / \u5DF2\u770B\u7684\u5267\u96C6\u96C6\u6570\uFF09\u540C\u6B65\u5230 trakt.tv \u5386\u53F2\u3002\u9700\u8981\u5728 Trakt \u5E94\u7528\u7BA1\u7406\u9875(trakt.tv/oauth/applications)\u6CE8\u518C\u5E94\u7528\uFF0C\u628A Client ID \u4E0E Secret \u586B\u5230\u8FD9\u91CC\uFF0C\u518D\u70B9\u300C\u8FDE\u63A5 Trakt\u300D\u5B8C\u6210\u8BBE\u5907\u6388\u6743\u3002": 'Sync watch history (finished movies / watched episodes) to trakt.tv. Register an app at trakt.tv/oauth/applications, paste Client ID & Secret, then click "Connect Trakt".',
    "\u51ED\u8BC1\u5DF2\u4FDD\u5B58\uFF0C\u5C1A\u672A\u8FDE\u63A5\u3002": "Credentials saved, not connected.",
    "\u672A\u914D\u7F6E\u3002": "Not configured.",
    "Client ID \u4E0E Secret \u5747\u5FC5\u586B\uFF08\u6E05\u9664\u8BF7\u7528\u300C\u6E05\u9664\u51ED\u8BC1\u300D\uFF09\u3002": 'Both Client ID and Secret are required (use "Clear credentials" to remove).',
    "\u64AD\u653E\u65F6\u5B9E\u65F6\u6253\u70B9\u5230 Trakt\uFF08\u5F00\u59CB/\u6682\u505C/\u770B\u5B8C\u226580% \u81EA\u52A8\u8BB0\u5F55\uFF09\uFF0C\u9700\u5148\u8FDE\u63A5 Trakt\u3002": "Scrobble to Trakt while playing (start / pause / \u226580% watched). Connect Trakt first.",
    "\u6B63\u5728\u83B7\u53D6\u8BBE\u5907\u7801\u2026": "Fetching device code\u2026",
    "1. \u6253\u5F00\u6388\u6743\u9875\uFF1A": "1. Open the auth page:",
    "2. \u8F93\u5165\u6388\u6743\u7801\uFF1A": "2. Enter the code:",
    "3. \u6388\u6743\u540E\u672C\u7A97\u53E3\u81EA\u52A8\u5B8C\u6210\u8FDE\u63A5\uFF08\u7B49\u5F85\u4E2D\u2026\uFF09": "3. This window connects automatically once approved (waiting\u2026)",
    "\u7B49\u5F85\u6388\u6743\u4E2D\u2026": "Waiting for approval\u2026",
    "\u5DF2\u8FDE\u63A5 Trakt \u2713": "Connected to Trakt \u2713",
    "\u540C\u6B65\u4E2D\u2026\uFF08\u626B\u63CF\u5A92\u4F53\u5E93\u5E76\u5199\u5165 Trakt\uFF0C\u53EF\u80FD\u9700\u8981\u4E00\u70B9\u65F6\u95F4\uFF09": "Syncing\u2026 (scanning library and writing to Trakt, may take a while)",
    "\u300C\u5F39\u5E55\u6837\u5F0F\u300D\uFF08\u900F\u660E\u5EA6/\u5B57\u53F7/\u63CF\u8FB9\u7B49\uFF09\u8BF7\u5728\u64AD\u653E\u65F6\u901A\u8FC7 MPV \u5E95\u90E8\u63A7\u5236\u680F\u8C03\u6574\uFF1B\u672C\u5361\u7BA1\u7406 B\u7AD9 \u5F39\u5E55\u7684\u5C4F\u853D\u3002": "Adjust danmaku style (opacity / size / outline) via the MPV bottom bar during playback; this card handles Bilibili danmaku blocking.",
    "\u767B\u5F55\u4E0E Cookie\u3001\u805A\u5408\u9608\u503C": "Login, Cookie & merge threshold",
    "\u5F00\u653E API \u51ED\u8BC1\uFF08AppId / Secret\uFF09": "Open API credentials (AppId / Secret)",
    "\u670D\u52A1\u5730\u5740\u4E0E\u8FDE\u901A\u6D4B\u8BD5": "Service address & connection test",
    "\u5C4F\u853D\u7C7B\u578B\u3001\u5C4F\u853D\u8BCD\u3001\u5F39\u5E55\u6587\u4EF6\u5939": "Block types, keywords & danmaku folder",
    "\u5C4F\u853D\u7C7B\u578B\u4E0E\u5C4F\u853D\u8BCD\u4E8E\u4E0B\u4E00\u6B21 B\u7AD9 \u5F39\u5E55\u52A0\u8F7D\u65F6\u751F\u6548\u3002": "Block types and keywords take effect on the next Bilibili danmaku load.",
    "\u5185\u7F6E\u5171\u4EAB\u51ED\u8BC1\u5DF2\u88AB\u5F39\u5F39play\u5B98\u65B9\u63A5\u53E3\u5C01\u7981\uFF08\u5F39\u5E55\u6052\u300C\u65E0\u6570\u636E\u300D\uFF09\u3002\u5728\u5F39\u5F39play\u5F00\u653E\u5E73\u53F0\u6CE8\u518C\u5E94\u7528\u540E\uFF0C\u586B\u5165\u4E13\u5C5E AppId \u4E0E Secret \u5373\u53EF\u6062\u590D\uFF1B\u4E24\u9879\u90FD\u586B\u624D\u751F\u6548\uFF0C\u6E05\u9664\u540E\u56DE\u843D\u5185\u7F6E\u51ED\u8BC1\u3002\u4E0B\u6B21 MPV \u64AD\u653E\u65F6\u751F\u6548\u3002": "The built-in shared credential is banned by dandanplay (danmaku always empty). Register an app on the dandanplay open platform and fill your AppId & Secret to restore; both required. Takes effect on next MPV play.",
    "AppId \u4E0E Secret \u4E24\u9879\u90FD\u5FC5\u586B\uFF08\u6E05\u9664\u8BF7\u7528\u300C\u6E05\u9664\u51ED\u8BC1\u300D\uFF09\u3002": 'Both AppId and Secret are required (use "Clear credentials" to remove).',
    "\u5DF2\u4FDD\u5B58\uFF0C\u4E0B\u6B21 MPV \u64AD\u653E\u65F6\u751F\u6548\u3002": "Saved; takes effect on next MPV play.",
    "\u5DF2\u6E05\u9664\uFF0C\u56DE\u843D\u811A\u672C\u5185\u7F6E\u5171\u4EAB\u51ED\u8BC1\uFF0C\u4E0B\u6B21 MPV \u64AD\u653E\u65F6\u751F\u6548\u3002": "Cleared; falls back to the built-in credential on next MPV play.",
    "\u5DF2\u4FDD\u5B58\u81EA\u5B9A\u4E49\u51ED\u8BC1\uFF0C\u4E0B\u6B21 MPV \u64AD\u653E\u65F6\u751F\u6548\u3002": "Custom credential saved; takes effect on next MPV play.",
    "\u5DF2\u914D\u7F6E\u81EA\u5B9A\u4E49\u51ED\u8BC1": "Custom credential configured",
    "\u672A\u914D\u7F6E\uFF08\u5185\u7F6E\u5171\u4EAB\u51ED\u8BC1\u5DF2\u88AB\u5F39\u5F39play \u5C01\u7981\uFF0C\u5F39\u5E55\u6052\u300C\u65E0\u6570\u636E\u300D\uFF09": 'Not configured (the built-in shared credential is banned by dandanplay \u2014 danmaku stays "no data")',
    "\u5DF2\u5F00\u542F\u4F46\u672A\u586B\u670D\u52A1\u5730\u5740 \u2014\u2014 \u5C55\u5F00\u300C\u670D\u52A1\u5730\u5740\u4E0E\u8FDE\u901A\u6D4B\u8BD5\u300D\u586B\u5199\u540E\u70B9\u4FDD\u5B58\u3002": 'Enabled but no service address \u2014 open "Service address & connection test", fill it in and save.',
    "\u586B\u5165 NAS \u4E0A\u90E8\u7F72\u7684 danmu_api \u670D\u52A1\u5730\u5740\uFF08\u805A\u5408\u54D4\u54E9/\u7231\u5947\u827A/\u4F18\u9177/\u817E\u8BAF\u7B49\u591A\u5E73\u53F0\u5F39\u5E55\uFF0C\u5BC6\u5EA6\u901A\u5E38\u9AD8\u4E8E\u5355\u6E90 B\u7AD9\uFF09\u3002\u5F00\u542F\u540E\u4F5C\u4E3A\u5F39\u5E55\u4F18\u9009\u6E90\uFF0C\u672A\u547D\u4E2D\u6216\u672A\u542F\u7528\u65F6\u81EA\u52A8\u964D\u7EA7\u5230\u5185\u7F6E B\u7AD9 \u5F39\u5E55\u83B7\u53D6\u3002\u4E0B\u6B21 MPV \u64AD\u653E\u65F6\u751F\u6548\u3002": "Enter the address of the danmu_api service deployed on your NAS (aggregates Bilibili / iQiyi / Youku / Tencent and more, usually denser than Bilibili alone). When on it becomes the preferred danmaku source and falls back to the built-in Bilibili fetch on a miss or when disabled. Takes effect on next MPV play.",
    "\u542F\u7528\u81EA\u5EFA\u5F39\u5E55\u63A5\u53E3\uFF08\u4F18\u5148\u4E8E B\u7AD9\u5F39\u5E55\uFF09": "Use the self-hosted danmaku API (preferred over Bilibili)",
    "\u5DF2\u4FDD\u5B58\u5E76\u542F\u7528\uFF0C\u4E0B\u6B21 MPV \u64AD\u653E\u65F6\u751F\u6548\u3002": "Saved and enabled; takes effect on next MPV play.",
    "\u5DF2\u4FDD\u5B58\u5E76\u5173\u95ED\uFF0C\u56DE\u843D\u5185\u7F6E B\u7AD9 \u5F39\u5E55\u83B7\u53D6\u3002": "Saved and disabled; falls back to the built-in Bilibili fetch.",
    "\u6B63\u5728\u6D4B\u8BD5\u8FDE\u63A5\u2026": "Testing connection\u2026",
    "\u8FDE\u63A5\u6B63\u5E38": "Connection OK",
    "\u8FDE\u63A5\u5931\u8D25": "Connection failed",
    "\u5DF2\u542F\u7528\u81EA\u5EFA\u5F39\u5E55\u63A5\u53E3\u4F5C\u4E3A\u4F18\u9009\u6E90\uFF0C\u672A\u547D\u4E2D\u65F6\u81EA\u52A8\u964D\u7EA7\u5230 B\u7AD9\u3002": "Self-hosted danmaku API enabled as the preferred source; falls back to Bilibili on a miss.",
    "\u63D2\u5E27\u5F15\u64CE": "Interpolation engine",
    "\u5F15\u64CE\u8DEF\u5F84\uFF08SVP \u76EE\u5F55 / RIFE \u53EF\u6267\u884C\u6587\u4EF6\uFF0C\u7559\u7A7A=\u81EA\u52A8\u63A2\u6D4B\uFF09": "Engine path (SVP dir / RIFE binary, empty = auto-detect)",
    "\u64AD\u653E\u65F6\u53EF\u5728 MPV \u5E95\u90E8\u63A7\u5236\u680F\u70B9\u300C\u63D2\u5E27\u300D\u6309\u94AE\u5B9E\u65F6\u5F00\u5173\u3002\u9009 SVP/RIFE \u9700\u672C\u673A\u5DF2\u5B89\u88C5\u5BF9\u5E94\u5F15\u64CE\u5E76\u914D\u597D\uFF0C\u672A\u5B89\u88C5\u65F6\u81EA\u52A8\u56DE\u9000 MPV \u5185\u7F6E\u5E73\u6ED1\u8FD0\u52A8\uFF1B\u9009 N \u5361\u9700 RTX50+ \u5E76\u5728 NVIDIA App \u5F00\u542F\u300CSmooth Motion\uFF08\u89C6\u9891\uFF09\u300D\u3002": 'Toggle interpolation live via the "Interpolation" button on the MPV bottom bar. SVP/RIFE need the engine installed locally (falls back to MPV built-in otherwise); NVIDIA needs RTX50+ with "Smooth Motion" enabled in NVIDIA App.',
    "\u6E32\u67D3\u9884\u8BBE": "Render preset",
    "\u6E32\u67D3\u7BA1\u7EBF(vo)\u53D8\u66F4\u9700\u91CD\u542F\u5E94\u7528\u540E\u751F\u6548\uFF1B\u753B\u8D28\u6863\u4F4D\u4EA6\u53EF\u88AB\u300C\u7740\u8272\u5668/ICC\u300D\u8BBE\u7F6E\u53E0\u52A0\u3002": "Render pipeline (vo) changes need an app restart; the quality tier can be further adjusted by shader / ICC settings.",
    "\u70B9\u51FB\u300C\u5237\u65B0\u300D\u52A0\u8F7D\u8BCA\u65AD\u4FE1\u606F\u2026": 'Click "Refresh" to load diagnostics\u2026',
    "\u7EC4\u4EF6\u65E5\u5FD7\uFF08\u6309\u7EC4\u4EF6\u5355\u72EC\u63A7\u5236\uFF09": "Component logs (per-component control)",
    "\u5173\u95ED\u65F6\u63A7\u5236\u53F0\u4EC5\u663E\u793A \u8B66\u544A/\u9519\u8BEF\uFF1B\u5F00\u542F\u540E\u53EF\u5355\u72EC\u63A7\u5236\u5404\u7EC4\u4EF6\u662F\u5426\u8F93\u51FA\u8BE6\u7EC6\u65E5\u5FD7(INFO/DEBUG)\u3002": "When off, the console shows warnings/errors only; when on, control verbose logging (INFO/DEBUG) per component.",
    "\u81EA\u52A8\u52A0\u8F7D\u98DE\u725B/\u5F71\u7247\u5E93\u8DF3\u8FC7\u6570\u636E\uFF1B\u53EF\u5728\u64AD\u653E\u65F6\u663E\u793A\u300C\u8DF3\u8FC7\u7247\u5934/\u7247\u5C3E\u300D\u6309\u94AE\uFF0C\u6216\u5F00\u542F\u540E\u81EA\u52A8\u8DF3\u8FC7\u3002": 'Auto-load fnOS / library skip data; show "Skip intro/outro" buttons during playback, or auto-skip when enabled.',
    "\u652F\u6301\u4F7F\u7528\u624B\u67C4\uFF08Xbox/PS/\u901A\u7528\uFF09\u9065\u63A7\uFF1A\u64AD\u653E\u4E2D\u63A7\u5236\u64AD\u653E\u5668\uFF08\u64AD\u653E\u6682\u505C/\u5FEB\u9000\u5FEB\u8FDB/\u500D\u901F/\u4E0B\u4E00\u96C6\uFF09\uFF0C\u672A\u64AD\u653E\u65F6\u5728\u5F71\u89C6\u754C\u9762\u5BFC\u822A\uFF08\u65B9\u5411\u952E/\u786E\u8BA4/\u8FD4\u56DE\uFF09\u3002\u53EF\u81EA\u5B9A\u4E49\u5404\u529F\u80FD\u5BF9\u5E94\u7684\u6309\u952E\u3002": "Use a gamepad (Xbox / PS / generic): control playback (play-pause / seek / speed / next) while playing, navigate the UI otherwise. Buttons are remappable.",
    "\u672A\u68C0\u6D4B\u5230\u624B\u67C4\uFF08\u5148\u6309\u4E00\u4E0B\u624B\u67C4\u4EFB\u610F\u952E\u6FC0\u6D3B\uFF09": "No gamepad detected (press any button to activate)",
    "\u6B7B\u533A\u8D8A\u5927\u6447\u6746\u9700\u63A8\u8D8A\u5927\u529B\u624D\u54CD\u5E94\uFF1B\u65B9\u5411\u9608\u503C\u540C\u7406\u3002\u957F\u6309\u5EF6\u8FDF/\u8FDE\u8DF3\u95F4\u9694\u63A7\u5236\u767D\u6846\u8FDE\u7EED\u79FB\u52A8\u8282\u594F\uFF08\u4EC5\u7126\u70B9\u5BFC\u822A\u65F6\uFF09\u3002\u4FDD\u5B58\u540E\u7ACB\u5373\u751F\u6548\u3002": "A larger deadzone needs a stronger stick push; same for the d-pad threshold. Hold delay / turbo interval set the focus-box move rhythm (focus nav only). Applies immediately on save.",
    "\u5DF2\u4FDD\u5B58 \u2713 \u7ACB\u5373\u751F\u6548": "Saved \u2713 applied immediately",
    "\u4FDD\u5B58\u5931\u8D25\uFF1A\u624B\u67C4\u63D2\u4EF6\u672A\u5C31\u7EEA": "Save failed: gamepad plugin not ready",
    "\u5DF2\u6062\u590D\u9ED8\u8BA4 \u2713": "Defaults restored \u2713",
    "\u{1F3AC} \u98DE\u725B\u5F71\u89C6": "\u{1F3AC} fnOS TV",
    "\u57FA\u4E8E\u98DE\u725B\u5F71\u89C6\uFF08fnOS TV\uFF09\u6253\u9020\u7684\u589E\u5F3A\u684C\u9762\u5BA2\u6237\u7AEF\uFF0C\u91C7\u7528 Electron + \u4E9A\u514B\u529B\u73BB\u7483 UI\u3002\u652F\u6301 MPV \u64AD\u653E\u5668\u3001B\u7AD9\u5F39\u5E55\u3001\u81EA\u5B9A\u4E49\u900F\u660E\u5EA6\u4E0E\u6A21\u7CCA\u6548\u679C\u3002": "An enhanced desktop client for fnOS TV, built with Electron + an acrylic glass UI. Supports MPV, Bilibili danmaku, custom transparency & blur.",
    "\u7248\u672C\uFF1A\u83B7\u53D6\u4E2D\u2026": "Version: loading\u2026",
    "\u{1F517} GitHub \u9879\u76EE\u5730\u5740": "\u{1F517} GitHub project",
    "\u5DF2\u91CD\u7F6E\u4E3A\u81EA\u52A8\uFF08\u5F53\u524D\u5F71\u89C6\u8FDE\u63A5\u6839\u8DEF\u5F84\uFF09": "Reset to auto (current TV connection root)",
    "\u91CD\u7F6E\u5931\u8D25": "Reset failed",
    "\u4E3A Bangumi \u6BCF\u65E5\u653E\u9001\u3001TMDB\uFF08\u5F71\u89C6\u53D1\u73B0/\u6D77\u62A5\uFF09\u7B49\u6570\u636E\u6E90\u6307\u5B9A\u4EE3\u7406\u5165\u53E3\u3002\u652F\u6301 HTTP / HTTPS / SOCKS5\uFF0C\u53EF\u586B\u8D26\u53F7\u5BC6\u7801\u9274\u6743\u3002\u4F18\u5148\u7EA7\u4F4E\u4E8E\u73AF\u5883\u53D8\u91CF HTTPS_PROXY\uFF08\u5DF2\u8BBE\u73AF\u5883\u53D8\u91CF\u5219\u5B83\u5148\u751F\u6548\uFF09\u3002\u5F00\u542F\u5F00\u5173\u5E76\u586B\u5199\u5730\u5740\u540E\u624D\u751F\u6548\u3002": "Proxy endpoint for Bangumi daily / TMDB (discovery / posters) sources. HTTP / HTTPS / SOCKS5 with optional auth. Lower priority than the HTTPS_PROXY env var. Takes effect after enabling and filling the address.",
    "\u4E3B\u673A:\u7AEF\u53E3\uFF0C\u5982 127.0.0.1:7890": "host:port, e.g. 127.0.0.1:7890",
    "\u8D26\u53F7\uFF08\u53EF\u9009\uFF09": "Username (optional)",
    "\u5BC6\u7801\uFF08\u53EF\u9009\uFF09": "Password (optional)",
    "\u5F00\u542F\u540E\uFF0C\u9996\u9875\u8F6E\u64AD\u56FE\u53F3\u4FA7\u7684\u6587\u5B57\u6807\u9898\u4F1A\u88AB\u66FF\u6362\u4E3A TMDB \u7684\u900F\u660E Logo \u56FE\uFF08\u4EC5\u5F53\u8BE5\u5267\u96C6\u5728 TMDB \u6709\u900F\u660E Logo \u65F6\uFF09\u3002\u5173\u95ED\u5219\u4FDD\u7559\u539F\u59CB\u6587\u5B57\u6807\u9898\u3002": "When on, the carousel text title is replaced by the TMDB transparent logo (only when available). Off keeps the original text title.",
    "\u641C\u7D22\u8BBE\u7F6E\u2026\uFF08Ctrl+F\uFF09": "Search settings\u2026 (Ctrl+F)",
    "\u5DF2\u767B\u5F55\u8C46\u74E3 \u2713": "Douban logged in \u2713",
    '\u672A\u767B\u5F55\u8C46\u74E3\uFF08\u70B9"\u626B\u7801\u767B\u5F55"\uFF09': 'Douban not logged in (click "Scan to log in")',
    "\u72B6\u6001\u83B7\u53D6\u5931\u8D25": "Failed to get status",
    "\u5DF2\u767B\u5F55 \u2713": "Logged in \u2713",
    "\u672A\u767B\u5F55": "Not logged in",
    "\u4E8C\u7EF4\u7801\u5E93\u52A0\u8F7D\u5931\u8D25": "QR library failed to load",
    "\u8BF7\u7528 B\u7AD9 APP \u626B\u7801": "Scan with the Bilibili app",
    "\u767B\u5F55\u6210\u529F\uFF01": "Login successful!",
    "\u4E8C\u7EF4\u7801\u5DF2\u8FC7\u671F\uFF0C\u8BF7\u91CD\u65B0\u70B9\u51FB\u626B\u7801\u767B\u5F55": "QR expired, click scan to log in again"
  };
  var cachedLang = null;
  function getLang() {
    if (cachedLang) return cachedLang;
    try {
      const v = localStorage.getItem(LS_KEY2);
      if (v === "zh" || v === "en") {
        cachedLang = v;
        return cachedLang;
      }
    } catch {
    }
    try {
      cachedLang = /^en/i.test(navigator.language || "") ? "en" : "zh";
    } catch {
      cachedLang = "zh";
    }
    return cachedLang;
  }
  function setLang(lang) {
    cachedLang = lang;
    try {
      localStorage.setItem(LS_KEY2, lang);
    } catch {
    }
    try {
      window.dispatchEvent(new CustomEvent(LANG_EVENT, { detail: lang }));
    } catch {
    }
  }
  function interpolate(tpl, params) {
    if (!params) return tpl;
    return tpl.replace(/\{(\w+)\}/g, (m, k) => Object.prototype.hasOwnProperty.call(params, k) ? String(params[k]) : m);
  }
  function t(zh, params) {
    var _a;
    const out = getLang() === "en" ? (_a = EN[zh]) != null ? _a : zh : zh;
    return interpolate(out, params);
  }

  // src/preload/plugins/embyWall.ts
  setOnShowsReady(injectCarousel);
  function handle2() {
    const base = location.origin;
    log("handle start");
    try {
      if (localStorage.getItem("fntv-perf-mode") === "1") {
        document.documentElement.classList.add("fnos-perf");
      }
    } catch (_) {
    }
    if (!document.getElementById("fntv-perf-style")) {
      const perfSt = document.createElement("style");
      perfSt.id = "fntv-perf-style";
      perfSt.textContent = [
        "/* [lc-1014] \u6027\u80FD\u6A21\u5F0F\u603B\u95F8\uFF1A\u4F4E\u914D\u673A\u5173\u6389\u4E00\u5207\u5408\u6210\u5668\u8D1F\u62C5\u2014\u2014\u52A8\u753B/\u8FC7\u6E21\u538B\u5230\u8FD1\u96F6, \u78E8\u7802\u5168\u5173 */",
        /* [lc-1099] 选择器必须带伪元素: * 不匹配 ::before/::after, 面板/弹窗光泽扫过与骨架 shimmer 全在伪元素上 */
        "html.fnos-perf *,html.fnos-perf *::before,html.fnos-perf *::after{",
        "  animation-duration:.01ms!important;",
        "  animation-iteration-count:1!important;",
        "  animation-delay:0ms!important;",
        "  transition-duration:.01ms!important;",
        "  transition-delay:0ms!important;",
        "  scroll-behavior:auto!important;",
        "}",
        /* body 亚克力(mainwin .fnos-tv-page body, 特异性 0,1,1)必须被稳定压过, 故单列高特异性规则 */
        "html.fnos-perf *,html.fnos-perf *::before,html.fnos-perf *::after{backdrop-filter:none!important;-webkit-backdrop-filter:none!important}",
        "html.fnos-perf .fnos-tv-page body{backdrop-filter:none!important;-webkit-backdrop-filter:none!important}",
        /* 详情页全屏底图: 保留低透画面但去掉 52px 大模糊(常驻合成器大头) */
        "html.fnos-perf .fnos-detail-backdrop__img{filter:none!important}",
        /* [lc-1017] 性能模式同时掐掉底图交叉淡换/整层淡出过渡, 保持零合成开销 */
        "html.fnos-perf .fnos-detail-backdrop__img,html.fnos-perf .fnos-detail-backdrop{transition:none!important}",
        /* [lc-1099] 首页轮播保留基本切换动画: 四种样式的切换层开 .4s 过渡例外(特异度 0,2,1 压过总闸 0,1,1);
           Ken Burns 底图缩放/信息区 stagger/进度回缩弹跳仍被总闸压掉(animationend 照触发, 状态机不卡死) */
        "html.fnos-perf .fntv-s1-track,html.fnos-perf .fnos-slide-item,html.fnos-perf .fntv-s3-card,html.fnos-perf .fntv-s4-card{",
        "  transition-duration:.4s!important;",
        "  transition-delay:0ms!important;",
        "}",
        /* [lc-1079] 性能模式关掉磨砂(backdrop-filter)后, 页面赖以可读的磨砂没了, 若底色本身透明就整页全透:
           玻璃「背景层:无」(data-fntv-glass-bg=none)时 body 被 glassUI 清成 transparent(透桌面语义),
           非玻璃低透明度(--fnos-alpha 拖到 0)时 body 也近乎透明 —— 二者在磨砂被关后都=全透。
           性能模式补不透明底色: 玻璃模式画在 html 上(特异度高于 glassUI 的 html 0.003 底), 透明 body 之下即有底,
           且 bg=fluid 时 body 的流体渐变仍叠在该底之上不受影响; 非玻璃直接给 body 实底(明暗双套)。 */
        "html.fnos-perf[data-fntv-glass].fnos-tv-page{",
        "  background:var(--fntv-amb-base,#eef0f7)!important;",
        "  background-color:var(--fntv-amb-base,#eef0f7)!important;",
        "}",
        "html.fnos-perf:not([data-fntv-glass]).fnos-tv-page body{",
        "  background:#f6f8fd!important;",
        "  background-color:#f6f8fd!important;",
        "}",
        "html.fnos-perf:not([data-fntv-glass]).dark.fnos-tv-page body{",
        "  background:#140f21!important;",
        "  background-color:#140f21!important;",
        "}"
      ].join("\n");
      (document.head || document.documentElement).appendChild(perfSt);
    }
    injectVideoPreviewExternalPlay();
    const syncTvPageClass = () => {
      document.documentElement.classList.toggle("fnos-tv-page", isFntvTvPage());
    };
    syncTvPageClass();
    let _lastPath = location.pathname;
    const _tvClassTimer = window.setInterval(() => {
      if (location.pathname !== _lastPath) {
        _lastPath = location.pathname;
        syncTvPageClass();
        log("[TV\u7C7B\u540C\u6B65]", location.pathname, "isTv=", isFntvTvPage());
      }
    }, 400);
    window.addEventListener("beforeunload", () => window.clearInterval(_tvClassTimer));
    if (!isFntvTvPage()) {
      injectNativeReturnButton();
      injectExternalPlayButton();
      return;
    }
    document.documentElement.classList.add("fnos-tv-page");
    const logNav = (label) => log("NAV", label, location.href);
    logNav("init");
    injectUiThemeStyle();
    applyUiTheme();
    removeThemeModeSetting();
    let _themeTimer = 0;
    const _themeObserver = new MutationObserver(() => {
      clearTimeout(_themeTimer);
      _themeTimer = window.setTimeout(() => {
        applyUiTheme();
        removeThemeModeSetting();
      }, 150);
    });
    _themeObserver.observe(document.documentElement, { attributes: true, attributeFilter: ["class", "style"], childList: true, subtree: true });
    window.addEventListener("beforeunload", () => _themeObserver.disconnect());
    try {
      const _mq = window.matchMedia("(prefers-color-scheme: dark)");
      const _onSys = () => {
        if (getUiTheme() === "system") applyUiTheme();
      };
      if (typeof _mq.addEventListener === "function") _mq.addEventListener("change", _onSys);
      else if (typeof _mq.addListener === "function") _mq.addListener(_onSys);
    } catch (e) {
    }
    (() => {
      const a = localStorage.getItem("fnos-glass-alpha");
      const b = localStorage.getItem("fnos-glass-blur");
      if (a) document.documentElement.style.setProperty("--fnos-alpha", a);
      if (b) document.documentElement.style.setProperty("--fnos-blur", b + "px");
    })();
    const _isOpaqueLight = (bg) => {
      if (!bg) return false;
      const m = bg.match(/rgba?\(([^)]+)\)/);
      if (!m) return false;
      const parts = m[1].split(",").map((s) => parseFloat(s.trim()));
      const [r, g, b, a = 1] = parts;
      if (a < 0.05) return false;
      return r >= 220 && g >= 220 && b >= 220;
    };
    const _isProtectedOverlay = (el, cs) => {
      if (el.id === "fnos-settings-panel") return true;
      if (typeof el.closest === "function" && el.closest("#fnos-settings-panel")) return true;
      const role = el.getAttribute("role");
      if (role && ["menu", "menuitem", "listbox", "option", "dialog", "tooltip", "combobox", "select"].includes(role)) return true;
      const cls = el.className || "";
      if (typeof cls === "string") {
        const overlayKw = ["dropdown", "popover", "menu-", "-menu", "modal", "tooltip", "sheet-", "select-", "popup", "flyout", "context-menu", "command-palette", "datepicker", "date-picker", "datepicker-month"];
        const lower = cls.toLowerCase();
        for (const kw of overlayKw) {
          if (lower.includes(kw)) return true;
        }
      }
      const pos = cs.position;
      if (pos === "absolute" || pos === "fixed") {
        const rect = el.getBoundingClientRect();
        if (rect.width * rect.height < 15e4 || rect.width < 200) return true;
        if (pos === "fixed") {
          const zi = parseInt(cs.zIndex || "0", 10);
          if (!isNaN(zi) && zi > 5e3) return true;
        }
      }
      const boxShadow = cs.boxShadow || "";
      if (boxShadow !== "none" && boxShadow.includes("0px") && (boxShadow.includes("rgba(0") || boxShadow.includes("rgb(0"))) {
        const rect = el.getBoundingClientRect();
        if (rect.width < 600 && rect.height < 400) return true;
      }
      return false;
    };
    const _WW_SKIP_TAGS = /* @__PURE__ */ new Set(["HTML", "HEAD", "SCRIPT", "STYLE", "LINK", "META", "SVG", "PATH", "CANVAS", "IMG", "VIDEO", "IFRAME", "BODY"]);
    const _whitewashCheck = (el) => {
      if (_WW_SKIP_TAGS.has(el.tagName)) return "skip";
      if (el.dataset.fnosClear === "1") return "keep";
      if (el.dataset.fnosUi === "1" || typeof el.closest === "function" && el.closest('[data-fnos-ui="1"]')) return "skip";
      try {
        const cs = getComputedStyle(el);
        if (_isProtectedOverlay(el, cs)) return "skip";
        if (_isOpaqueLight(cs.backgroundColor)) {
          el.style.setProperty("background", "transparent", "important");
          el.style.setProperty("background-color", "transparent", "important");
          el.dataset.fnosClear = "1";
          return "fixed";
        }
      } catch (_) {
      }
      return "keep";
    };
    const _whitewashSubtree = (root) => {
      let fixed = 0;
      if (_whitewashCheck(root) === "fixed") fixed++;
      const sub = root.querySelectorAll("*");
      for (let i = 0; i < sub.length; i++) {
        if (_whitewashCheck(sub[i]) === "fixed") fixed++;
      }
      return fixed;
    };
    let _whitewashPasses = 0;
    const _forceDatePickerDark = () => {
      if (!getEffectiveDark()) return;
      const picks = Array.from(document.querySelectorAll('.semi-datepicker, .semi-datepicker-container, [class*="datepicker"][class*="month"]'));
      if (!picks.length) return;
      for (const pickRaw of picks) {
        const pick = pickRaw;
        pick.style.setProperty("background", "rgba(28, 26, 38, 0.97)", "important");
        pick.style.setProperty("background-color", "rgba(28, 26, 38, 0.97)", "important");
        pick.style.setProperty("color", "#e8e6f0", "important");
        const sub = Array.from(pick.querySelectorAll("*"));
        for (let i = 0; i < sub.length; i++) {
          const e = sub[i];
          const cs = getComputedStyle(e);
          const bg = cs.backgroundColor;
          if (_isOpaqueLight(bg)) {
            e.style.setProperty("background", "transparent", "important");
            e.style.setProperty("background-color", "transparent", "important");
            e.dataset.fnosClear = "1";
          }
        }
      }
      const navBtns = Array.from(document.querySelectorAll(".semi-datepicker-navigation button, .semi-datepicker-month button"));
      for (let i = 0; i < navBtns.length; i++) {
        const b = navBtns[i];
        b.style.setProperty("background", "rgba(255,255,255,0.08)", "important");
        b.style.setProperty("background-color", "rgba(255,255,255,0.08)", "important");
        b.style.setProperty("border", "1px solid rgba(255,255,255,0.14)", "important");
        b.style.setProperty("color", "#e8e6f0", "important");
        b.style.setProperty("box-shadow", "none", "important");
      }
      const cells = Array.from(document.querySelectorAll(".semi-datepicker-day, .semi-datepicker-weekday-item, .semi-datepicker-month-grid"));
      for (let i = 0; i < cells.length; i++) {
        cells[i].style.setProperty("color", "#cfcbe0", "important");
      }
    };
    const _globalWhitewashRemover = () => {
      _whitewashPasses++;
      let fixedCount = 0;
      let skippedCount = 0;
      const all = document.querySelectorAll("*");
      for (let i = 0; i < all.length; i++) {
        const r = _whitewashCheck(all[i]);
        if (r === "fixed") fixedCount++;
        else if (r === "skip") skippedCount++;
      }
      if (_whitewashPasses % 20 === 1 || fixedCount > 0) {
        log("whitewash pass", _whitewashPasses, "fixed", fixedCount, "skipped-overlay", skippedCount);
      }
    };
    let _rcPasses = 0;
    const _roundedCheck = (el) => {
      var _a;
      if (el === document.body || el === document.documentElement) return false;
      try {
        const cs = getComputedStyle(el);
        if (cs.position !== "fixed") return false;
        const vw = window.innerWidth;
        const vh = window.innerHeight;
        const rect = el.getBoundingClientRect();
        if (rect.width < vw * 0.8 || rect.height < vh * 0.8) return false;
        if (el.dataset.fnosRounded === "1") return false;
        el.style.setProperty("border-radius", "16px", "important");
        el.style.setProperty("overflow", "hidden", "important");
        el.style.setProperty("clip-path", "inset(0 round 16px)", "important");
        el.style.setProperty("-webkit-clip-path", "inset(0 round 16px)", "important");
        if (el.dataset.fnosUi !== "1") {
          const bgImg = cs.backgroundImage;
          if (bgImg && bgImg !== "none") {
            el.style.setProperty("background-image", "none", "important");
          }
          const bg = cs.backgroundColor;
          if (bg && bg !== "rgba(0, 0, 0, 0)") {
            const bm = bg.match(/rgba?\(([^)]+)\)/);
            if (bm) {
              const parts = bm[1].split(",").map((s) => parseFloat(s.trim()));
              if (parts[0] > 200 && parts[1] > 200 && parts[2] > 200 && ((_a = parts[3]) != null ? _a : 1) > 0.1) {
                el.style.setProperty("background", "transparent", "important");
                el.style.setProperty("background-color", "transparent", "important");
              }
            }
          }
        }
        el.dataset.fnosRounded = "1";
        return true;
      } catch (_) {
      }
      return false;
    };
    const _globalRoundedCornerEnforcer = () => {
      _rcPasses++;
      let fixedCount = 0;
      const all = document.querySelectorAll("*");
      for (let i = 0; i < all.length; i++) {
        if (_roundedCheck(all[i])) fixedCount++;
      }
      if (_rcPasses % 20 === 1 || fixedCount > 0) {
        log("rounded-corner pass", _rcPasses, "fixed-fullscreen", fixedCount);
      }
    };
    setTimeout(_globalRoundedCornerEnforcer, 800);
    setTimeout(_globalRoundedCornerEnforcer, 2500);
    setTimeout(_globalRoundedCornerEnforcer, 4500);
    const _pendingClear = [];
    const _pendingRound = [];
    const _collectAdded = (muts, sink) => {
      for (let i = 0; i < muts.length; i++) {
        const an = muts[i].addedNodes;
        for (let j = 0; j < an.length; j++) {
          if (an[j].nodeType === 1) sink.push(an[j]);
        }
      }
    };
    let _rcTimer = 0;
    const _rcObs = new MutationObserver((muts) => {
      _collectAdded(muts, _pendingRound);
      clearTimeout(_rcTimer);
      _rcTimer = window.setTimeout(() => {
        const batch = _pendingRound.splice(0, _pendingRound.length);
        let fixed = 0;
        for (const root of batch) {
          if (_roundedCheck(root)) fixed++;
          const sub = root.querySelectorAll("*");
          for (let i = 0; i < sub.length; i++) {
            if (_roundedCheck(sub[i])) fixed++;
          }
        }
        if (fixed > 0) log("rounded-corner incremental fixed", fixed);
      }, 200);
    });
    _rcObs.observe(document.body, { childList: true, subtree: true });
    window.addEventListener("beforeunload", () => {
      _rcObs.disconnect();
      clearInterval(_rcInterval);
    });
    const _rcInterval = setInterval(_globalRoundedCornerEnforcer, 2e4);
    setTimeout(() => {
      _globalWhitewashRemover();
      _forceDatePickerDark();
    }, 500);
    setTimeout(() => {
      _globalWhitewashRemover();
      _forceDatePickerDark();
    }, 2e3);
    setTimeout(() => {
      _globalWhitewashRemover();
      _forceDatePickerDark();
    }, 4e3);
    let _wwTimer = 0;
    const _wwObs = new MutationObserver((muts) => {
      _collectAdded(muts, _pendingClear);
      clearTimeout(_wwTimer);
      _wwTimer = window.setTimeout(() => {
        const batch = _pendingClear.splice(0, _pendingClear.length);
        let fixed = 0;
        for (const root of batch) fixed += _whitewashSubtree(root);
        if (fixed > 0) log("whitewash incremental fixed", fixed);
        _forceDatePickerDark();
      }, 200);
    });
    _wwObs.observe(document.body, { childList: true, subtree: true });
    window.addEventListener("beforeunload", () => _wwObs.disconnect());
    setInterval(() => {
      _globalWhitewashRemover();
      _forceDatePickerDark();
    }, 2e4);
    const openDrawer = (d) => {
      d.style.setProperty("display", "flex", "important");
      applySidebarGlass(d);
      requestAnimationFrame(() => requestAnimationFrame(() => d.classList.add("drawer-open")));
    };
    function applySidebarGlass(drawer) {
      var _a;
      const kids = Array.from(drawer.children);
      for (let i = 0; i < kids.length; i++) {
        const child = kids[i];
        if ((_a = child.classList) == null ? void 0 : _a.contains("absolute")) continue;
        const panel = child;
        panel.style.setProperty("background", "var(--fnos-sidebar-bg)", "important");
        panel.style.setProperty("backdrop-filter", "var(--fnos-sb-bf)", "important");
        panel.style.setProperty("-webkit-backdrop-filter", "var(--fnos-sb-bf)", "important");
        panel.style.setProperty("border-right", "var(--fnos-sidebar-border)", "important");
        panel.style.setProperty("box-shadow", "var(--fnos-sidebar-shadow)", "important");
        const descendants = panel.querySelectorAll("*");
        for (let j = 0; j < descendants.length; j++) {
          const el = descendants[j];
          if (el.id === "fnos-switch-system-btn" || el.id === "fnos-settings-btn" || el.id === "fnos-feedback-choice-btn" || el.closest("#fnos-sidebar-actions")) continue;
          const bg = getComputedStyle(el).backgroundColor;
          if (isOpaqueLightBg(bg)) {
            el.style.setProperty("background", "transparent", "important");
            el.style.setProperty("background-color", "transparent", "important");
          }
        }
        injectSettingsUI(panel);
        break;
      }
      drawer.style.setProperty("background", "rgba(200,195,210,.12)", "important");
      drawer.style.setProperty("backdrop-filter", "var(--fnos-drawer-bf)", "important");
      drawer.style.setProperty("-webkit-backdrop-filter", "var(--fnos-drawer-bf)", "important");
    }
    let _beautifyToggle = null;
    let _beautifyPaint = null;
    function buildAppearanceControls() {
      const storedAlpha = parseFloat(localStorage.getItem("fnos-glass-alpha") || "0.68");
      const storedBlur = parseInt(localStorage.getItem("fnos-glass-blur") || "30", 10);
      const alphaPct = Math.max(0, Math.min(100, Math.round((0.95 - storedAlpha) / 0.9 * 100)));
      const wrap = document.createElement("div");
      wrap.id = "fnos-appearance-ctrl";
      wrap.style.cssText = "display:flex;flex-direction:column;gap:2px;";
      wrap.innerHTML = '<div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:8px;"><span style="font-weight:600;letter-spacing:.5px;">\u4E9A\u514B\u529B\u900F\u660E\u5EA6</span><span id="fnos-alpha-val" style="opacity:.85;">' + alphaPct + '%</span></div><input id="fnos-alpha" type="range" min="0" max="100" value="' + alphaPct + '" style="width:100%;accent-color:var(--fnos-ui-accent);cursor:pointer;"><div style="display:flex;justify-content:space-between;align-items:center;margin:12px 0 8px;"><span style="font-weight:600;letter-spacing:.5px;">\u80CC\u666F\u6A21\u7CCA</span><span id="fnos-blur-val" style="opacity:.85;">' + storedBlur + 'px</span></div><input id="fnos-blur" type="range" min="0" max="100" value="' + storedBlur + '" style="width:100%;accent-color:var(--fnos-ui-accent);cursor:pointer;">';
      const alphaInput = wrap.querySelector("#fnos-alpha");
      const alphaVal = wrap.querySelector("#fnos-alpha-val");
      const blurInput = wrap.querySelector("#fnos-blur");
      const blurVal = wrap.querySelector("#fnos-blur-val");
      alphaInput.addEventListener("input", () => {
        const pct = parseInt(alphaInput.value, 10);
        const a = (0.05 + (100 - pct) / 100 * 0.9).toFixed(3);
        document.documentElement.style.setProperty("--fnos-alpha", a);
        if (alphaVal) alphaVal.textContent = pct + "%";
        localStorage.setItem("fnos-glass-alpha", a);
      });
      blurInput.addEventListener("input", () => {
        const px = parseInt(blurInput.value, 10);
        document.documentElement.style.setProperty("--fnos-blur", px + "px");
        if (blurVal) blurVal.textContent = px + "px";
        localStorage.setItem("fnos-glass-blur", String(px));
      });
      return wrap;
    }
    function injectSettingsUI(panel) {
      let ctrl = panel.querySelector("#fnos-glass-ctrl");
      if (!ctrl) ctrl = panel.querySelector("#fnos-sidebar-actions");
      if (!ctrl) {
        ctrl = document.createElement("div");
        ctrl.id = "fnos-sidebar-actions";
        ctrl.style.cssText = "position:sticky;bottom:10px;flex-shrink:0;box-sizing:border-box;margin:14px 12px 0;width:calc(100% - 24px);padding:14px 14px 16px;border-radius:14px;display:flex;flex-direction:column;gap:6px;background:var(--fnos-sidebar-btn-bg)!important;backdrop-filter:blur(14px);-webkit-backdrop-filter:blur(14px);border:1px solid rgba(255,255,255,.28);box-shadow:0 4px 16px rgba(0,0,0,.18);color:#fff;font-size:12px;user-select:none;";
        panel.appendChild(ctrl);
      }
      if (ctrl.querySelector("#fnos-settings-btn")) return;
      const btn = document.createElement("button");
      btn.id = "fnos-settings-btn";
      btn.type = "button";
      btn.textContent = "\u2699 \u8BBE\u7F6E";
      btn.style.cssText = "box-sizing:border-box;width:100%;padding:10px 12px;border-radius:12px;cursor:pointer;background:var(--fnos-sidebar-btn-bg)!important;color:#fff;font-size:13px;font-weight:600;border:1px solid rgba(255,255,255,.28);backdrop-filter:blur(14px);-webkit-backdrop-filter:blur(14px);box-shadow:0 4px 16px rgba(0,0,0,.18);";
      btn.addEventListener("click", (e) => {
        var _a;
        e.stopPropagation();
        const ov = document.getElementById("fnos-settings-panel");
        if (ov && ov.style.display === "flex") ov.style.display = "none";
        else openSettingsPanel(panel);
        (_a = window.fntvCloseSidebar) == null ? void 0 : _a.call(window);
      });
      ctrl.prepend(btn);
      if (!ctrl.querySelector("#fnos-feedback-choice-btn")) {
        const fbChoiceBtn = document.createElement("button");
        fbChoiceBtn.id = "fnos-feedback-choice-btn";
        fbChoiceBtn.type = "button";
        fbChoiceBtn.textContent = "\u8F6F\u4EF6\u53CD\u9988\u5EFA\u8BAE";
        fbChoiceBtn.style.cssText = "box-sizing:border-box;width:100%;padding:10px 12px;border-radius:12px;cursor:pointer;background:var(--fnos-sidebar-btn-bg)!important;color:#fff;font-size:13px;font-weight:600;border:1px solid rgba(255,255,255,.28);backdrop-filter:blur(14px);-webkit-backdrop-filter:blur(14px);box-shadow:0 4px 16px rgba(0,0,0,.18);text-align:center;";
        fbChoiceBtn.addEventListener("click", (e) => {
          var _a;
          e.stopPropagation();
          openFeedbackChoiceModal();
          (_a = window.fntvCloseSidebar) == null ? void 0 : _a.call(window);
        });
        ctrl.appendChild(fbChoiceBtn);
      }
      if (!ctrl.querySelector("#fnos-sidebar-version")) {
        const verLine = document.createElement("div");
        verLine.id = "fnos-sidebar-version";
        verLine.style.cssText = "margin-top:10px;padding-top:8px;border-top:1px solid rgba(255,255,255,.15);text-align:center;font-size:11.5px;letter-spacing:.3px;color:rgba(255,255,255,.5);user-select:none;";
        verLine.textContent = "v\u2026";
        ctrl.appendChild(verLine);
        try {
          ipcRenderer.send("get-version");
          ipcRenderer.once("version-info", (_e, info) => {
            if (info && info.version) verLine.textContent = "v" + info.version;
          });
        } catch (_) {
        }
      }
      buildSettingsPanel();
    }
    function escapeHtml2(s) {
      return s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;");
    }
    function inlineMd(s) {
      s = s.replace(/`([^`]+)`/g, (_m, c) => `<code>${c}</code>`);
      s = s.replace(/\*\*([^*]+)\*\*/g, "<strong>$1</strong>");
      s = s.replace(/__([^_]+)__/g, "<strong>$1</strong>");
      s = s.replace(/\*([^*\n]+)\*/g, "<em>$1</em>");
      s = s.replace(/(^|[^\w])_([^_\n]+)_/g, "$1<em>$2</em>");
      s = s.replace(/\[([^\]]+)\]\(([^)\s]+)\)/g, (_m, t2, u) => {
        const safe = /^https?:\/\//i.test(u) ? u : "#";
        return `<a href="${safe}" target="_blank" rel="noopener">${t2}</a>`;
      });
      return s;
    }
    function renderMarkdown(md) {
      const lines = md.replace(/\r\n/g, "\n").split("\n");
      let html = "";
      let listType = "";
      const closeList = () => {
        if (listType) {
          html += `</${listType}>`;
          listType = "";
        }
      };
      const isBlockStart = (l) => /^(#{1,6}\s|>\s?|\s*[-*+]\s|\s*\d+\.\s|```)/.test(l) || /^(\-{3,}|\*{3,}|_{3,})$/.test(l.trim());
      let i = 0;
      while (i < lines.length) {
        let line = lines[i];
        if (/^```/.test(line)) {
          closeList();
          i++;
          const buf3 = [];
          while (i < lines.length && !/^```/.test(lines[i])) {
            buf3.push(lines[i]);
            i++;
          }
          i++;
          html += `<pre><code>${escapeHtml2(buf3.join("\n"))}</code></pre>`;
          continue;
        }
        if (/^(\-{3,}|\*{3,}|_{3,})$/.test(line.trim())) {
          closeList();
          html += "<hr>";
          i++;
          continue;
        }
        const h = line.match(/^(#{1,6})\s+(.*)$/);
        if (h) {
          closeList();
          const lvl = h[1].length;
          html += `<h${lvl}>${inlineMd(escapeHtml2(h[2].trim()))}</h${lvl}>`;
          i++;
          continue;
        }
        if (/^>\s?/.test(line)) {
          closeList();
          const buf3 = [];
          while (i < lines.length && /^>\s?/.test(lines[i])) {
            buf3.push(lines[i].replace(/^>\s?/, ""));
            i++;
          }
          html += `<blockquote>${inlineMd(escapeHtml2(buf3.join("\n"))).replace(/\n/g, "<br>")}</blockquote>`;
          continue;
        }
        if (/\|/.test(line) && i + 1 < lines.length && /^\s*\|?[\s:|-]+\|?\s*$/.test(lines[i + 1]) && /-/.test(lines[i + 1])) {
          closeList();
          const splitRow = (r) => r.replace(/^\s*\|/, "").replace(/\|$/, "").split("|").map((c) => c.trim());
          const headers = splitRow(line);
          i += 2;
          const rows = [];
          while (i < lines.length && /\|/.test(lines[i]) && lines[i].trim() !== "") {
            rows.push(splitRow(lines[i]));
            i++;
          }
          let t2 = "<table><thead><tr>";
          headers.forEach((hd) => {
            t2 += `<th>${inlineMd(escapeHtml2(hd))}</th>`;
          });
          t2 += "</tr></thead><tbody>";
          rows.forEach((r) => {
            t2 += "<tr>";
            headers.forEach((_hd, idx) => {
              t2 += `<td>${inlineMd(escapeHtml2(r[idx] || ""))}</td>`;
            });
            t2 += "</tr>";
          });
          t2 += "</tbody></table>";
          html += t2;
          continue;
        }
        const ul = line.match(/^\s*[-*+]\s+(.*)$/);
        const ol = line.match(/^\s*\d+\.\s+(.*)$/);
        if (ul || ol) {
          const type = ul ? "ul" : "ol";
          if (listType !== type) {
            closeList();
            html += `<${type}>`;
            listType = type;
          }
          const content = ul ? ul[1] : ol[1];
          html += `<li>${inlineMd(escapeHtml2(content))}</li>`;
          i++;
          continue;
        }
        if (line.trim() === "") {
          closeList();
          i++;
          continue;
        }
        closeList();
        const buf2 = [line];
        i++;
        while (i < lines.length && lines[i].trim() !== "" && !isBlockStart(lines[i])) {
          buf2.push(lines[i]);
          i++;
        }
        html += `<p>${inlineMd(escapeHtml2(buf2.join("\n"))).replace(/\n/g, "<br>")}</p>`;
      }
      closeList();
      return `<div class="md-body">${html}</div>`;
    }
    function ensureMdStyle() {
      if (document.getElementById("fnos-md-style")) return;
      const st = document.createElement("style");
      st.id = "fnos-md-style";
      st.textContent = `
.md-body{font-size:13px;line-height:1.7;color:#3d445e;}
.md-body h1{font-size:20px;font-weight:700;margin:14px 0 10px;color:#262c44;border-bottom:1px solid rgba(109,127,242,.22);padding-bottom:6px;}
.md-body h2{font-size:17px;font-weight:700;margin:16px 0 8px;color:#262c44;}
.md-body h3{font-size:15px;font-weight:600;margin:14px 0 6px;color:#3d445e;}
.md-body h4{font-size:13.5px;font-weight:600;margin:12px 0 6px;color:#3d445e;}
.md-body p{margin:8px 0;}
.md-body ul,.md-body ol{margin:8px 0;padding-left:22px;}
.md-body li{margin:3px 0;}
.md-body code{background:rgba(109,127,242,.12);padding:1px 5px;border-radius:4px;font-family:Consolas,Menlo,monospace;font-size:12px;color:#3d55c8;}
.md-body pre{background:rgba(40,48,84,.06);border:1px solid rgba(109,127,242,.18);border-radius:8px;padding:12px 14px;overflow-x:auto;margin:8px 0;}
.md-body pre code{background:none;padding:0;color:#3d445e;}
.md-body blockquote{margin:8px 0;padding:6px 12px;border-left:3px solid rgba(109,127,242,.4);background:rgba(109,127,242,.06);color:#5a6480;}
.md-body a{color:#4a6fd4;text-decoration:underline;}
.md-body hr{border:none;border-top:1px solid rgba(109,127,242,.22);margin:14px 0;}
.md-body strong{font-weight:700;}
.md-body table{border-collapse:collapse;margin:10px 0;width:100%;font-size:12.5px;}
.md-body th,.md-body td{border:1px solid rgba(109,127,242,.25);padding:6px 9px;text-align:left;}
.md-body th{background:rgba(109,127,242,.10);font-weight:700;}
`;
      document.head.appendChild(st);
    }
    function openHistoryModal() {
      if (document.getElementById("fnos-history-overlay")) return;
      const ov = document.createElement("div");
      ov.id = "fnos-history-overlay";
      ov.setAttribute("data-fnos-ui", "1");
      ov.style.cssText = [
        "position:fixed",
        "inset:0",
        "z-index:2147483647",
        "display:flex",
        "align-items:center",
        "justify-content:center",
        "background:rgba(28,20,40,.40)",
        "backdrop-filter:blur(5px)",
        "-webkit-backdrop-filter:blur(5px)",
        "opacity:0",
        "transition:opacity .18s ease",
        'font-family:"Segoe UI Variable","Segoe UI",system-ui,-apple-system,sans-serif'
      ].join(";") + ";";
      const card = document.createElement("div");
      card.setAttribute("data-fnos-ui", "1");
      card.style.cssText = [
        "position:relative",
        "display:flex",
        "flex-direction:column",
        "width:92%",
        "max-width:780px",
        "height:82vh",
        "max-height:760px",
        "background:rgba(252,247,253,.98)!important",
        "backdrop-filter:blur(30px) saturate(135%)",
        "-webkit-backdrop-filter:blur(30px) saturate(135%)",
        "border-radius:16px",
        "box-shadow:0 18px 50px rgba(80,60,110,.30), inset 0 1px 0 rgba(255,255,255,.7)",
        "color:#3d445e",
        "overflow:hidden",
        "transform:scale(.96)",
        "transition:transform .18s cubic-bezier(.22,.61,.36,1)"
      ].join(";") + ";";
      const header = document.createElement("div");
      header.style.cssText = "display:flex;align-items:center;justify-content:space-between;padding:16px 20px;border-bottom:1px solid rgba(109,127,242,.18);flex-shrink:0;";
      const hTitle = document.createElement("div");
      hTitle.textContent = "\u5386\u53F2\u7248\u672C";
      hTitle.style.cssText = "font-size:16px;font-weight:700;color:#262c44;";
      const dlBtn = document.createElement("a");
      dlBtn.textContent = "\u5386\u53F2\u7248\u672C\u4E0B\u8F7D";
      dlBtn.href = "https://pan.baidu.com/s/5oy1iYKBLdfxP55pgXO5X1g";
      dlBtn.target = "_blank";
      dlBtn.rel = "noopener";
      dlBtn.style.cssText = "display:inline-flex;align-items:center;padding:6px 14px;border-radius:8px;font-size:13px;font-weight:600;color:#fff;background:rgba(78,102,220,.90);text-decoration:none;letter-spacing:.3px;transition:background .18s ease;";
      dlBtn.onmouseenter = () => {
        dlBtn.style.background = "rgba(124,93,255,.95)";
      };
      dlBtn.onmouseleave = () => {
        dlBtn.style.background = "rgba(78,102,220,.90)";
      };
      const closeBtn = document.createElement("div");
      closeBtn.textContent = "\u2715";
      closeBtn.style.cssText = "width:30px;height:30px;display:flex;align-items:center;justify-content:center;border-radius:8px;cursor:pointer;font-size:15px;color:#6a5e7e;background:rgba(109,127,242,.10);";
      closeBtn.onmouseenter = () => {
        closeBtn.style.background = "rgba(109,127,242,.22)";
      };
      closeBtn.onmouseleave = () => {
        closeBtn.style.background = "rgba(109,127,242,.10)";
      };
      closeBtn.onclick = () => closeHistory();
      header.appendChild(hTitle);
      header.appendChild(dlBtn);
      header.appendChild(closeBtn);
      card.appendChild(header);
      const body = document.createElement("div");
      body.style.cssText = "display:flex;flex:1;min-height:0;";
      const listPane = document.createElement("div");
      listPane.style.cssText = "width:230px;flex-shrink:0;border-right:1px solid rgba(109,127,242,.18);overflow-y:auto;padding:8px;display:flex;flex-direction:column;gap:4px;";
      const contentPane = document.createElement("div");
      contentPane.style.cssText = "flex:1;min-width:0;overflow-y:auto;padding:18px 22px;color:#3d445e;word-break:break-word;";
      contentPane.innerHTML = '<div class="md-body"><p style="color:#9a8eae;font-size:13px;">\u8BF7\u9009\u62E9\u5DE6\u4FA7\u7684\u5386\u53F2\u7248\u672C\u67E5\u770B\u66F4\u65B0\u5185\u5BB9\u3002</p></div>';
      ensureMdStyle();
      body.appendChild(listPane);
      body.appendChild(contentPane);
      card.appendChild(body);
      ov.appendChild(card);
      document.body.appendChild(ov);
      requestAnimationFrame(() => {
        ov.style.opacity = "1";
        card.style.transform = "scale(1)";
      });
      ov.addEventListener("click", (e) => {
        if (e.target === ov) closeHistory();
      });
      function closeHistory() {
        ov.style.opacity = "0";
        ov.style.pointerEvents = "none";
        card.style.transform = "scale(.96)";
        setTimeout(() => ov.remove(), 180);
      }
      ipcRenderer.invoke("settings:list-changelogs").then((list) => {
        listPane.innerHTML = "";
        if (!list || !list.length) {
          const empty = document.createElement("div");
          empty.textContent = "\u672A\u627E\u5230\u5386\u53F2\u7248\u672C\u6587\u4EF6";
          empty.style.cssText = "padding:12px;font-size:12px;color:#9a8eae;";
          listPane.appendChild(empty);
          return;
        }
        list.forEach((item) => {
          const row = document.createElement("div");
          row.style.cssText = "padding:9px 11px;border-radius:9px;cursor:pointer;font-size:13px;color:#4a3d5e;transition:background .12s;";
          row.textContent = item.title || item.name;
          row.onmouseenter = () => {
            if (row.dataset.active !== "1") row.style.background = "rgba(109,127,242,.10)";
          };
          row.onmouseleave = () => {
            if (row.dataset.active !== "1") row.style.background = "transparent";
          };
          row.onclick = () => {
            listPane.querySelectorAll('[data-active="1"]').forEach((el) => {
              el.style.background = "transparent";
              el.dataset.active = "0";
            });
            row.dataset.active = "1";
            row.style.background = "rgba(109,127,242,.20)";
            contentPane.innerHTML = '<div class="md-body"><p style="color:#9a8eae;">\u52A0\u8F7D\u4E2D\u2026</p></div>';
            contentPane.scrollTop = 0;
            ipcRenderer.invoke("settings:read-changelog", item.name).then((res) => {
              if (res && res.ok) {
                contentPane.innerHTML = renderMarkdown(res.content);
                contentPane.scrollTop = 0;
              } else {
                contentPane.innerHTML = '<div class="md-body"><p style="color:#c0504d;">\u8BFB\u53D6\u5931\u8D25\uFF1A' + escapeHtml2(String(res && res.error || "\u672A\u77E5\u9519\u8BEF")) + "</p></div>";
              }
            }).catch((err) => {
              contentPane.innerHTML = '<div class="md-body"><p style="color:#c0504d;">\u8BFB\u53D6\u5931\u8D25\uFF1A' + escapeHtml2(String(err)) + "</p></div>";
            });
          };
          listPane.appendChild(row);
        });
      }).catch((err) => {
        listPane.innerHTML = "";
        const e = document.createElement("div");
        e.textContent = "\u52A0\u8F7D\u5931\u8D25\uFF1A" + String(err);
        e.style.cssText = "padding:12px;font-size:12px;color:#c0504d;";
        listPane.appendChild(e);
      });
    }
    function buildSettingsPanel() {
      if (document.getElementById("fnos-settings-panel")) return;
      const mkBtn = (text, small = false) => {
        const b = document.createElement("button");
        b.type = "button";
        b.textContent = t(text);
        if (small) {
          b.style.cssText = "padding:7px 12px;border-radius:9px;cursor:pointer;font-size:11.5px;font-weight:600;background:var(--fnos-ui-btn-bg)!important;color:var(--fnos-ui-btn-text);border:none;transition:background .15s;";
          b.onmouseenter = () => {
            b.style.background = "var(--fnos-ui-btn-hover)!important";
          };
          b.onmouseleave = () => {
            b.style.background = "var(--fnos-ui-btn-bg)!important";
          };
        } else {
          b.style.cssText = "flex:1;padding:9px 10px;border-radius:9px;cursor:pointer;font-size:12px;font-weight:600;background:var(--fnos-ui-btn-bg2)!important;color:var(--fnos-ui-btn-text);border:none;transition:background .15s;";
          b.onmouseenter = () => {
            b.style.background = "var(--fnos-ui-btn-hover2)!important";
          };
          b.onmouseleave = () => {
            b.style.background = "var(--fnos-ui-btn-bg2)!important";
          };
        }
        return b;
      };
      const section = (titleText) => {
        const d = document.createElement("div");
        d.style.cssText = "border-radius:14px;background:var(--fnos-ui-input-bg)!important;background-image:linear-gradient(165deg,rgba(255,255,255,.05) 0%,rgba(255,255,255,.012) 60%)!important;overflow:hidden;display:flex;flex-direction:column;";
        if (titleText) {
          const ttl = document.createElement("div");
          ttl.textContent = t(titleText);
          ttl.style.cssText = "font-size:11.5px;font-weight:600;letter-spacing:.4px;color:var(--fnos-ui-sec);padding:12px 14px 0;flex:none;";
          d.appendChild(ttl);
        }
        const body = document.createElement("div");
        body.style.cssText = "padding:8px 12px 12px;flex:1 1 auto;display:flex;flex-direction:column;";
        d.appendChild(body);
        body.dataset.secBody = "1";
        return { el: d, body };
      };
      const mkFold = (labelText) => {
        const fold = document.createElement("div");
        fold.style.cssText = "display:flex;flex-direction:column;";
        fold.dataset.fold = "1";
        const header2 = document.createElement("div");
        header2.style.cssText = "display:flex;align-items:center;gap:5px;cursor:pointer;color:var(--fnos-ui-muted);font-size:11.5px;padding:5px 6px;border-radius:6px;user-select:none;transition:background .12s;";
        header2.onmouseenter = () => {
          header2.style.background = "var(--fnos-ui-row-hover)";
        };
        header2.onmouseleave = () => {
          header2.style.background = "transparent";
        };
        const caret = document.createElement("span");
        caret.textContent = "\u25B8";
        caret.style.cssText = "display:inline-block;transition:transform .12s;font-size:10px;flex:none;";
        const hlabel = document.createElement("span");
        hlabel.textContent = t(labelText);
        header2.appendChild(caret);
        header2.appendChild(hlabel);
        const body = document.createElement("div");
        body.style.cssText = "display:none;padding:0 0 2px 13px;";
        body.dataset.foldBody = "1";
        const setOpen = (v) => {
          body.style.display = v ? "block" : "none";
          caret.style.transform = v ? "rotate(90deg)" : "rotate(0deg)";
        };
        header2.addEventListener("click", () => setOpen(body.style.display === "none"));
        fold.appendChild(header2);
        fold.appendChild(body);
        fold.__setOpen = setOpen;
        return { fold, body, setOpen };
      };
      if (!document.getElementById("fnos-panel-anim-style")) {
        const animSt = document.createElement("style");
        animSt.id = "fnos-panel-anim-style";
        animSt.textContent = `@media (prefers-reduced-motion: no-preference){@keyframes fnos-panel-in{from{opacity:0}to{opacity:1}}@keyframes fnos-cat-in-r{from{opacity:0;transform:translateX(18px)}to{opacity:1;transform:none}}@keyframes fnos-cat-in-l{from{opacity:0;transform:translateX(-18px)}to{opacity:1;transform:none}}#fnos-settings-panel{animation:fnos-panel-in .2s ease-out both}#fnos-settings-mask{animation:fnos-panel-in .28s ease-out both}#fnos-settings-panel::before{content:"";position:absolute;top:-12%;bottom:-12%;left:0;width:55%;pointer-events:none;z-index:-1;background:linear-gradient(105deg,rgba(255,255,255,0) 0%,rgba(255,255,255,.05) 35%,rgba(255,255,255,.13) 50%,rgba(255,255,255,.05) 65%,rgba(255,255,255,0) 100%);transform:translateX(-160%) skewX(-14deg);animation:fnos-sheen 7s ease-in-out infinite;}@keyframes fnos-sheen{0%{transform:translateX(-160%) skewX(-14deg)}55%,100%{transform:translateX(310%) skewX(-14deg)}}}#fnos-settings-panel input[type=checkbox]{-webkit-appearance:none;appearance:none;width:38px;height:22px;border-radius:11px;flex-shrink:0;margin:0;background:var(--fnos-ui-border-strong,rgba(120,120,128,.32));position:relative;cursor:pointer;transition:background .2s ease;}#fnos-settings-panel input[type=checkbox]::after{content:'';position:absolute;top:2px;left:2px;width:18px;height:18px;border-radius:50%;background:#fff;box-shadow:0 1px 3px rgba(0,0,0,.28);transition:transform .2s cubic-bezier(.3,.7,.4,1);}#fnos-settings-panel input[type=checkbox]:checked{background:var(--fnos-ui-accent)}#fnos-settings-panel input[type=checkbox]:checked::after{transform:translateX(16px)}html.fnos-perf:not(.dark) #fnos-settings-panel{--fnos-ui-sec:#3f5ec8;--fnos-ui-accent:#4c63e0;--fnos-ui-muted2:#5f6a8c;}html:not(.fnos-perf):not(.dark) #fnos-settings-panel{--fnos-ui-sec:#2f4aa8;--fnos-ui-accent:#4c63e0;--fnos-ui-muted:#454e69;--fnos-ui-muted2:#454e69;--fnos-ui-btn-text2:#454e69;}html:not(.fnos-perf).dark #fnos-settings-panel{--fnos-ui-sec:#b0c0fa;--fnos-ui-accent:#4c63e0;--fnos-ui-muted:#b6bfd9;--fnos-ui-muted2:#b6bfd9;--fnos-ui-btn-text2:#b6bfd9;}`;
        (document.head || document.documentElement).appendChild(animSt);
      }
      const overlay = document.createElement("div");
      overlay.id = "fnos-settings-panel";
      overlay.setAttribute("data-fnos-ui", "1");
      overlay.style.cssText = "position:fixed;z-index:2147483600;display:none;flex-direction:column;width:min(680px,calc(100vw - 80px));height:min(820px,calc(100vh - 100px));max-height:calc(100vh - 100px);overflow:hidden;color:var(--fnos-ui-text);font-size:12.5px;line-height:1.45;background-image:linear-gradient(165deg,rgba(255,255,255,.06) 0%,rgba(255,255,255,.015) 45%,rgba(255,255,255,.005) 100%),var(--fnos-ui-panel-surface)!important;backdrop-filter:blur(30px) saturate(150%);-webkit-backdrop-filter:blur(30px) saturate(150%);box-shadow:inset 0 0 0 1px rgba(255,255,255,.22),inset 0 1px 0 rgba(255,255,255,.5),0 18px 50px rgba(80,60,120,.28),0 4px 16px rgba(80,60,120,.14);border-radius:18px;-webkit-app-region:no-drag;app-region:no-drag;";
      overlay.addEventListener("click", (e) => e.stopPropagation());
      const mask = document.createElement("div");
      mask.id = "fnos-settings-mask";
      mask.style.cssText = "position:fixed;inset:0;z-index:2147483599;display:none;background:rgba(18,14,28,.22);backdrop-filter:blur(2px);-webkit-backdrop-filter:blur(2px);-webkit-app-region:no-drag;app-region:no-drag;";
      let resetSettingsSearch = null;
      const closeSettingsPanel = () => {
        overlay.style.display = "none";
        mask.style.display = "none";
        if (resetSettingsSearch) resetSettingsSearch();
      };
      mask.addEventListener("click", () => closeSettingsPanel());
      document.addEventListener("keydown", (e) => {
        if (e.key === "Escape" && overlay.style.display === "flex") closeSettingsPanel();
      });
      const header = document.createElement("div");
      header.style.cssText = "display:flex;justify-content:space-between;align-items:center;padding:15px 16px 12px;flex-shrink:0;";
      const title = document.createElement("span");
      title.textContent = t("\u2699 \u8BBE\u7F6E");
      title.style.cssText = "font-size:15px;font-weight:700;color:var(--fnos-ui-text);letter-spacing:.3px;";
      const closeBtn = document.createElement("button");
      closeBtn.type = "button";
      closeBtn.textContent = "\u2715";
      closeBtn.setAttribute("aria-label", "\u5173\u95ED\u8BBE\u7F6E");
      closeBtn.style.cssText = "position:relative;z-index:2;width:36px;height:36px;flex-shrink:0;box-sizing:border-box;border-radius:10px;cursor:pointer;pointer-events:auto;font-size:16px;font-weight:700;background:var(--fnos-ui-btn-bg)!important;color:var(--fnos-ui-btn-text2);border:1px solid var(--fnos-ui-border-strong);display:flex;align-items:center;justify-content:center;transition:all .15s;line-height:1;-webkit-app-region:no-drag!important;app-region:no-drag!important;";
      closeBtn.onclick = (e) => {
        if (e) e.stopPropagation();
        closeSettingsPanel();
      };
      closeBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        closeSettingsPanel();
      }, true);
      closeBtn.addEventListener("pointerdown", (e) => {
        e.stopPropagation();
        closeSettingsPanel();
      });
      closeBtn.onmouseenter = () => {
        closeBtn.style.background = "rgba(240,90,90,.85)!important";
        closeBtn.style.color = "#fff";
        closeBtn.style.border = "1px solid rgba(240,90,90,.5)";
      };
      closeBtn.onmouseleave = () => {
        closeBtn.style.background = "var(--fnos-ui-btn-bg2)!important";
        closeBtn.style.color = "var(--fnos-ui-btn-text2)";
        closeBtn.style.border = "1px solid var(--fnos-ui-border-strong)";
      };
      header.appendChild(title);
      header.appendChild(closeBtn);
      overlay.appendChild(header);
      const bodyRow = document.createElement("div");
      bodyRow.style.cssText = "display:flex;flex:1 1 auto;min-height:0;";
      const leftNav = document.createElement("div");
      leftNav.style.cssText = "flex:0 0 30%;max-width:200px;min-width:130px;overflow-y:auto;padding:10px 8px;display:flex;flex-direction:column;gap:5px;background:var(--fnos-ui-nav-bg, rgba(125,110,160,.06));";
      const rightContent = document.createElement("div");
      rightContent.style.cssText = "flex:1 1 auto;min-width:0;overflow-y:auto;padding:14px 16px 16px;";
      bodyRow.appendChild(leftNav);
      bodyRow.appendChild(rightContent);
      overlay.appendChild(bodyRow);
      const secDebug = section("\u8C03\u8BD5\u65E5\u5FD7");
      const secDebugBody = secDebug.body;
      const secNet = section("\u7F51\u7EDC\u4E0E\u4EE3\u7406");
      const secBodyNet = secNet.body;
      const secUX = section("\u754C\u9762\u4E0E\u6D4F\u89C8");
      const secBodyUX = secUX.body;
      const secUpd = section("\u66F4\u65B0\u4E0E\u7EF4\u62A4");
      const secBodyUpd = secUpd.body;
      const _toggleHold = document.createElement("div");
      const addToggle = (label, targetBody) => {
        const row = document.createElement("label");
        row.style.cssText = "display:flex;justify-content:space-between;align-items:center;padding:8px 6px;cursor:pointer;border-radius:6px;transition:background .12s;";
        row.onmouseenter = () => {
          row.style.background = "var(--fnos-ui-row-hover)";
        };
        row.onmouseleave = () => {
          row.style.background = "transparent";
        };
        const span = document.createElement("span");
        span.textContent = t(label);
        span.style.cssText = "color:var(--fnos-ui-text);font-weight:500;";
        const sw = document.createElement("input");
        sw.type = "checkbox";
        sw.style.cssText = "width:38px;height:21px;cursor:pointer;accent-color:var(--fnos-ui-accent);";
        row.appendChild(span);
        row.appendChild(sw);
        (targetBody || _toggleHold).appendChild(row);
        return sw;
      };
      const swProxy = addToggle("\u4E0B\u8F7D\u4EE3\u7406", secBodyNet);
      const swHide = addToggle("\u9690\u85CF\u539F\u59CB\u64AD\u653E\u6309\u94AE");
      const swNas = addToggle("NAS \u672C\u5730\u7F51\u76D8\u4EE3\u7406", secBodyNet);
      const swWheel = addToggle("\u9F20\u6807\u6EDA\u8F6E\u6A2A\u5411\u6EDA\u52A8", secBodyUX);
      swProxy.addEventListener("change", () => {
        log("[\u5F00\u5173\u4FDD\u5B58] swProxy=" + swProxy.checked);
        ipcRenderer.invoke("settings:set-download-proxy", swProxy.checked).catch((e) => log("set-download-proxy failed", e));
      });
      swHide.addEventListener("change", () => {
        log("[\u5F00\u5173\u4FDD\u5B58] swHide=" + swHide.checked);
        ipcRenderer.invoke("settings:set-hide-play", swHide.checked).catch((e) => log("set-hide-play failed", e));
      });
      swNas.addEventListener("change", () => {
        log("[\u5F00\u5173\u4FDD\u5B58] swNas=" + swNas.checked);
        ipcRenderer.invoke("settings:set-nas-proxy", swNas.checked).catch((e) => log("set-nas-proxy failed", e));
      });
      swWheel.checked = S.wheelHScrollEnabled;
      swWheel.addEventListener("change", () => {
        S.wheelHScrollEnabled = swWheel.checked;
        log("[\u5F00\u5173\u4FDD\u5B58] swWheel=" + swWheel.checked);
        ipcRenderer.invoke("settings:set-wheel-hscroll", swWheel.checked).catch((e) => log("set-wheel-hscroll failed", e));
        wheelToScroll();
      });
      const themeRow = document.createElement("div");
      themeRow.style.cssText = "display:flex;align-items:center;justify-content:space-between;padding:8px 6px;gap:10px;";
      const themeLabel = document.createElement("span");
      themeLabel.textContent = t("\u4E3B\u9898\u6A21\u5F0F");
      themeLabel.style.cssText = "color:var(--fnos-ui-text);font-weight:500;white-space:nowrap;";
      const seg = document.createElement("div");
      seg.style.cssText = "display:inline-flex;background:var(--fnos-ui-input-bg);border-radius:9px;padding:3px;gap:2px;flex-shrink:0;";
      const themeModes = [["light", "\u6D45\u8272"], ["dark", "\u6DF1\u8272"], ["system", "\u8DDF\u968F\u7CFB\u7EDF"]];
      const themeBtns = [];
      themeModes.forEach(([mode, text]) => {
        const b = document.createElement("button");
        b.type = "button";
        b.textContent = t(text);
        b.dataset.mode = mode;
        b.style.cssText = "border:none;cursor:pointer;font-size:11.5px;font-weight:600;padding:5px 9px;border-radius:7px;background:transparent;color:var(--fnos-ui-btn-text);transition:all .15s;white-space:nowrap;";
        b.addEventListener("click", (e) => {
          e.stopPropagation();
          setUiTheme(mode);
          if (S.refreshThemeSeg) S.refreshThemeSeg();
        });
        seg.appendChild(b);
        themeBtns.push(b);
      });
      const refreshThemeSeg = () => {
        const cur = getUiTheme();
        themeBtns.forEach((b) => {
          const on = b.dataset.mode === cur;
          b.style.background = on ? "var(--fnos-ui-exit-on)" : "transparent";
          b.style.color = on ? "#fff" : "var(--fnos-ui-btn-text)";
        });
      };
      S.refreshThemeSeg = refreshThemeSeg;
      refreshThemeSeg();
      themeRow.appendChild(themeLabel);
      themeRow.appendChild(seg);
      const updFooter = document.createElement("div");
      updFooter.style.cssText = "padding:2px 0 0;flex-shrink:0;";
      const updGrid = document.createElement("div");
      updGrid.style.cssText = "display:grid;grid-template-columns:1fr 1fr;gap:8px;";
      const updBtn = mkBtn("\u68C0\u67E5\u66F4\u65B0", true);
      const updHistoryBtn = mkBtn("\u5386\u53F2\u7248\u672C", true);
      updGrid.appendChild(updBtn);
      updGrid.appendChild(updHistoryBtn);
      updFooter.appendChild(updGrid);
      const devSep = document.createElement("div");
      devSep.style.cssText = "display:flex;align-items:center;gap:8px;margin:12px 0 8px;color:var(--fnos-ui-muted);font-size:10.5px;opacity:.7;user-select:none;";
      devSep.innerHTML = '<span style="flex-shrink:0;">\u7EF4\u62A4 / \u5F00\u53D1\u8005</span><span style="flex:1;height:1px;background:var(--fnos-ui-border);"></span>';
      updFooter.appendChild(devSep);
      const devGrid = document.createElement("div");
      devGrid.style.cssText = "display:grid;grid-template-columns:1fr 1fr;gap:8px;";
      const patchBtn = mkBtn("\u5E94\u7528\u8865\u4E01", true);
      const rollbackBtn = mkBtn("\u56DE\u6EDA\u8865\u4E01", true);
      const testBtn = mkBtn("\u6D4B\u8BD5\u66F4\u65B0", true);
      const verSwitchBtn = mkBtn("\u7248\u53F7\u5207\u6362", true);
      devGrid.appendChild(patchBtn);
      devGrid.appendChild(rollbackBtn);
      devGrid.appendChild(testBtn);
      devGrid.appendChild(verSwitchBtn);
      updFooter.appendChild(devGrid);
      const testHint = document.createElement("div");
      testHint.textContent = t("\u{1F527} \u6D4B\u8BD5\u66F4\u65B0 / \u7248\u53F7\u5207\u6362\uFF1A\u5F00\u53D1\u8005\u6D4B\u8BD5\u901A\u9053\uFF0C\u9700\u89E3\u9501\u7801\uFF08\u666E\u901A\u7528\u6237\u65E0\u9700\u64CD\u4F5C\uFF09");
      testHint.style.cssText = "font-size:10.5px;color:var(--fnos-ui-muted);opacity:.75;text-align:center;margin-top:9px;line-height:1.5;";
      updFooter.appendChild(testHint);
      secBodyUpd.appendChild(updFooter);
      updBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        ipcRenderer.invoke("settings:check-update");
      });
      updHistoryBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        openHistoryModal();
      });
      patchBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        fntvOpenPatchApplyPopup(false);
      });
      testBtn.addEventListener("click", async (e) => {
        e.stopPropagation();
        if (testBtn.disabled) return;
        const code = await promptUnlockCode({
          title: "\u{1F527} \u5F00\u53D1\u8005\u6D4B\u8BD5\u66F4\u65B0",
          subtitle: "\u8BF7\u8F93\u5165\u89E3\u9501\u7801\u4EE5\u83B7\u53D6 Gitee \u6D4B\u8BD5\u8865\u4E01",
          onVerify: (c) => ipcRenderer.invoke("settings:verify-unlock-code", c).then((r) => !!r.ok)
        });
        if (code === null) return;
        openTestPatchWizard(code);
      });
      rollbackBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        ipcRenderer.invoke("settings:rollback-patch");
      });
      verSwitchBtn.addEventListener("click", async (e) => {
        e.stopPropagation();
        if (verSwitchBtn.disabled) return;
        const code = await promptUnlockCode({
          title: "\u7248\u53F7\u5207\u6362",
          subtitle: "\u8BF7\u8F93\u5165\u89E3\u9501\u7801\u4EE5\u81EA\u5B9A\u4E49\u8F6F\u4EF6\u7248\u672C\u53F7",
          onVerify: (c) => ipcRenderer.invoke("settings:verify-unlock-code", c).then((r) => !!r.ok)
        });
        if (code === null) return;
        openVersionSwitchModal(code);
      });
      function showPatchToast(msg) {
        let t2 = document.getElementById("fntv-patch-toast");
        if (!t2) {
          t2 = document.createElement("div");
          t2.id = "fntv-patch-toast";
          t2.style.cssText = "position:fixed;left:50%;top:18px;transform:translateX(-50%);z-index:99999;max-width:80vw;padding:8px 14px;border-radius:8px;font-size:12px;line-height:1.5;background:rgba(20,22,30,.92);color:#fff;box-shadow:0 4px 16px rgba(0,0,0,.4);pointer-events:none;opacity:0;transition:opacity .25s;white-space:pre-wrap;text-align:center;";
          document.body.appendChild(t2);
        }
        t2.textContent = msg;
        requestAnimationFrame(() => {
          if (t2) t2.style.opacity = "1";
        });
        setTimeout(() => {
          if (t2) t2.style.opacity = "0";
        }, 2400);
      }
      let _unlockResolve = null;
      function promptUnlockCode(opts) {
        return new Promise((resolve) => {
          let modal = document.getElementById("fntv-unlock-modal");
          if (!modal) {
            modal = document.createElement("div");
            modal.id = "fntv-unlock-modal";
            modal.setAttribute("data-fnos-ui", "1");
            modal.style.cssText = "position:fixed;z-index:2147483710;inset:0;display:none;align-items:center;justify-content:center;background:rgba(0,0,0,.5);";
            modal.addEventListener("click", (e) => {
              if (e.target === modal) {
                modal.remove();
                if (_unlockResolve) {
                  _unlockResolve(null);
                  _unlockResolve = null;
                }
              }
            });
            const card = document.createElement("div");
            card.style.cssText = "width:300px;border-radius:16px;padding:20px;color:var(--fnos-ui-text);background:var(--fnos-ui-panel-bg)!important;border:1px solid var(--fnos-ui-border-outer);box-shadow:0 18px 50px rgba(80,60,120,.28),0 4px 16px rgba(80,60,120,.14);backdrop-filter:blur(30px) saturate(150%);-webkit-backdrop-filter:blur(30px) saturate(150%);text-align:center;";
            const titleEl = document.createElement("div");
            titleEl.id = "fntv-unlock-title";
            titleEl.style.cssText = "font-size:16px;font-weight:800;color:var(--fnos-ui-pill-text);margin-bottom:4px;";
            card.appendChild(titleEl);
            const subEl = document.createElement("div");
            subEl.id = "fntv-unlock-subtitle";
            subEl.style.cssText = "font-size:12px;line-height:1.6;color:var(--fnos-ui-text);opacity:.8;margin-bottom:14px;";
            card.appendChild(subEl);
            const errEl = document.createElement("div");
            errEl.id = "fntv-unlock-err";
            errEl.style.cssText = "display:none;font-size:11.5px;color:#ff7a7a;font-weight:600;margin:-6px 0 8px;";
            card.appendChild(errEl);
            const input = document.createElement("input");
            input.type = "password";
            input.placeholder = t("\u89E3\u9501\u7801");
            input.id = "fntv-unlock-input";
            input.style.cssText = "width:100%;box-sizing:border-box;padding:9px 12px;border-radius:9px;font-size:13px;background:var(--fnos-ui-input-bg);color:var(--fnos-ui-text);border:1px solid var(--fnos-ui-border);outline:none;";
            card.appendChild(input);
            const row = document.createElement("div");
            row.style.cssText = "display:flex;gap:8px;margin-top:16px;";
            const cancelBtn = document.createElement("button");
            cancelBtn.type = "button";
            cancelBtn.textContent = t("\u53D6\u6D88");
            cancelBtn.style.cssText = "flex:1;padding:9px 0;border:none;border-radius:9px;font-size:13px;font-weight:600;cursor:pointer;background:var(--fnos-ui-input-bg);color:var(--fnos-ui-btn-text);";
            const okBtn = document.createElement("button");
            okBtn.type = "button";
            okBtn.textContent = t("\u786E\u5B9A");
            okBtn.style.cssText = "flex:1;padding:9px 0;border:none;border-radius:9px;font-size:13px;font-weight:700;cursor:pointer;background:linear-gradient(135deg,#8a6dd6,#6b4ec8)!important;color:#fff!important;border:1px solid rgba(255,255,255,.28)!important;box-shadow:0 4px 14px rgba(107,78,200,.38);";
            row.appendChild(cancelBtn);
            row.appendChild(okBtn);
            card.appendChild(row);
            modal.appendChild(card);
            document.body.appendChild(modal);
            const doClose = (val) => {
              modal.remove();
              if (_unlockResolve) {
                _unlockResolve(val);
                _unlockResolve = null;
              }
            };
            const doSubmit = () => {
              const code = (input.value || "").trim();
              if (!code) {
                errEl.style.display = "block";
                errEl.textContent = t("\u8BF7\u8F93\u5165\u89E3\u9501\u7801");
                return;
              }
              if (opts && opts.onVerify) {
                opts.onVerify(code).then((ok) => {
                  if (ok) {
                    doClose(code);
                  } else {
                    errEl.style.display = "block";
                    errEl.textContent = t("\u89E3\u9501\u4EE3\u7801\u9519\u8BEF\uFF0C\u8BF7\u91CD\u65B0\u8F93\u5165");
                  }
                }).catch(() => {
                  errEl.style.display = "block";
                  errEl.textContent = t("\u89E3\u9501\u7801\u9A8C\u8BC1\u5931\u8D25\uFF0C\u8BF7\u91CD\u8BD5");
                });
              } else {
                doClose(code);
              }
            };
            cancelBtn.addEventListener("click", (e) => {
              e.stopPropagation();
              doClose(null);
            });
            okBtn.addEventListener("click", (e) => {
              e.stopPropagation();
              doSubmit();
            });
            input.addEventListener("keydown", (e) => {
              e.stopPropagation();
              if (e.key === "Enter") doSubmit();
              else if (e.key === "Escape") doClose(null);
            });
          }
          const tEl = modal.querySelector("#fntv-unlock-title");
          if (tEl) tEl.textContent = opts && opts.title || "\u{1F527} \u5F00\u53D1\u8005\u6D4B\u8BD5\u66F4\u65B0";
          const sEl = modal.querySelector("#fntv-unlock-subtitle");
          if (sEl) sEl.textContent = opts && opts.subtitle || "\u8BF7\u8F93\u5165\u89E3\u9501\u7801\u4EE5\u83B7\u53D6 Gitee \u6D4B\u8BD5\u8865\u4E01";
          const eEl = modal.querySelector("#fntv-unlock-err");
          if (eEl) {
            eEl.style.display = "none";
            eEl.textContent = "";
          }
          _unlockResolve = resolve;
          modal.style.display = "flex";
          const inp = modal.querySelector("#fntv-unlock-input");
          if (inp) {
            inp.value = "";
            setTimeout(() => inp.focus(), 50);
          }
        });
      }
      let _verSwitchModal = null;
      function openVersionSwitchModal(code) {
        let modal = document.getElementById("fntv-version-switch-modal");
        if (!modal) {
          modal = document.createElement("div");
          modal.id = "fntv-version-switch-modal";
          modal.setAttribute("data-fnos-ui", "1");
          modal.style.cssText = "position:fixed;z-index:2147483711;inset:0;display:none;align-items:center;justify-content:center;background:rgba(0,0,0,.5);";
          modal.addEventListener("click", (e) => {
            if (e.target === modal) modal.remove();
          });
          const card = document.createElement("div");
          card.style.cssText = "width:300px;border-radius:16px;padding:20px;color:var(--fnos-ui-text);background:var(--fnos-ui-panel-bg)!important;border:1px solid var(--fnos-ui-border-outer);box-shadow:0 18px 50px rgba(80,60,120,.28),0 4px 16px rgba(80,60,120,.14);backdrop-filter:blur(30px) saturate(150%);-webkit-backdrop-filter:blur(30px) saturate(150%);text-align:center;";
          card.innerHTML = '<div style="font-size:16px;font-weight:800;color:var(--fnos-ui-pill-text);margin-bottom:4px;">\u7248\u53F7\u5207\u6362</div><div style="font-size:12px;line-height:1.6;color:var(--fnos-ui-text);opacity:.8;margin-bottom:6px;">\u8F93\u5165\u81EA\u5B9A\u4E49\u7248\u672C\u53F7\uFF08\u5982 9.9.9\uFF09\u6A21\u62DF\u65B0\u65E7\u7248\u672C\uFF0C\u6D4B\u8BD5\u66F4\u65B0\u68C0\u6D4B / \u8986\u76D6\u5B89\u88C5</div><div style="font-size:11px;line-height:1.5;color:var(--fnos-ui-muted);opacity:.7;margin-bottom:12px;">\u7559\u7A7A\u5E76\u786E\u5B9A = \u6062\u590D\u5B89\u88C5\u5305\u771F\u5B9E\u7248\u672C</div>';
          const input = document.createElement("input");
          input.type = "text";
          input.placeholder = t("\u4F8B\u5982 9.9.9");
          input.id = "fntv-version-switch-input";
          input.style.cssText = "width:100%;box-sizing:border-box;padding:9px 12px;border-radius:9px;font-size:13px;background:var(--fnos-ui-input-bg);color:var(--fnos-ui-text);border:1px solid var(--fnos-ui-border);outline:none;";
          card.appendChild(input);
          const row = document.createElement("div");
          row.style.cssText = "display:flex;gap:8px;margin-top:16px;";
          const cancelBtn = document.createElement("button");
          cancelBtn.type = "button";
          cancelBtn.textContent = t("\u53D6\u6D88");
          cancelBtn.style.cssText = "flex:1;padding:9px 0;border:none;border-radius:9px;font-size:13px;font-weight:600;cursor:pointer;background:var(--fnos-ui-input-bg);color:var(--fnos-ui-btn-text);";
          const okBtn = document.createElement("button");
          okBtn.type = "button";
          okBtn.textContent = t("\u786E\u5B9A");
          okBtn.style.cssText = "flex:1;padding:9px 0;border:none;border-radius:9px;font-size:13px;font-weight:700;cursor:pointer;background:linear-gradient(135deg,#8a6dd6,#6b4ec8)!important;color:#fff!important;border:1px solid rgba(255,255,255,.28)!important;box-shadow:0 4px 14px rgba(107,78,200,.38);";
          row.appendChild(cancelBtn);
          row.appendChild(okBtn);
          card.appendChild(row);
          modal.appendChild(card);
          document.body.appendChild(modal);
          const doClose = () => {
            modal.remove();
          };
          const doSubmit = () => {
            const v = (input.value || "").trim();
            okBtn.disabled = true;
            okBtn.textContent = t("\u63D0\u4EA4\u4E2D\u2026");
            ipcRenderer.invoke("settings:set-custom-version", code, v).then((r) => {
              doClose();
              if (r && r.ok) {
                showPatchToast(`\u7248\u53F7\u5DF2\u5207\u6362\u4E3A ${r.displayVersion || "(\u9ED8\u8BA4)"}${v ? "\uFF08\u91CD\u542F\u540E\u7248\u672C\u663E\u793A\u540C\u6B65\uFF09" : ""}`);
                ipcRenderer.send("get-version");
              } else {
                showPatchToast("\u7248\u53F7\u5207\u6362\u5931\u8D25\uFF1A" + (r && r.message || "\u672A\u77E5\u9519\u8BEF"));
              }
            }).catch(() => {
              okBtn.disabled = false;
              okBtn.textContent = t("\u786E\u5B9A");
              showPatchToast("\u7248\u53F7\u5207\u6362\u5931\u8D25\uFF1A\u4E3B\u8FDB\u7A0B\u65E0\u54CD\u5E94");
            });
          };
          cancelBtn.addEventListener("click", (e) => {
            e.stopPropagation();
            doClose();
          });
          okBtn.addEventListener("click", (e) => {
            e.stopPropagation();
            doSubmit();
          });
          input.addEventListener("keydown", (e) => {
            e.stopPropagation();
            if (e.key === "Enter") doSubmit();
            else if (e.key === "Escape") doClose();
          });
        }
        modal.style.display = "flex";
        const inp = modal.querySelector("#fntv-version-switch-input");
        if (inp) {
          inp.value = "";
          setTimeout(() => inp.focus(), 50);
        }
      }
      let _testWizardModal = null;
      let _testProgHandler = null;
      let _lastTestCode = "";
      let _testSelectedVersion = null;
      function openTestPatchWizard(code) {
        _lastTestCode = code;
        if (!_testWizardModal) {
          const modal = document.createElement("div");
          modal.id = "fntv-test-wizard";
          modal.setAttribute("data-fnos-ui", "1");
          modal.style.cssText = "position:fixed;z-index:2147483705;inset:0;display:none;align-items:center;justify-content:center;background:rgba(0,0,0,.5);";
          modal.addEventListener("click", (e) => {
            if (e.target === modal && modal.getAttribute("data-closable") === "1") closeTestPatchWizard();
          });
          const card = document.createElement("div");
          card.style.cssText = "width:300px;border-radius:16px;padding:20px;color:var(--fnos-ui-text);background:var(--fnos-ui-panel-bg)!important;border:1px solid var(--fnos-ui-border-outer);box-shadow:0 18px 50px rgba(80,60,120,.28),0 4px 16px rgba(80,60,120,.14);backdrop-filter:blur(30px) saturate(150%);-webkit-backdrop-filter:blur(30px) saturate(150%);text-align:center;";
          const body = document.createElement("div");
          body.id = "fntv-test-body";
          card.appendChild(body);
          modal.appendChild(card);
          document.body.appendChild(modal);
          _testWizardModal = modal;
        }
        _testWizardModal.style.display = "flex";
        _testWizardModal.setAttribute("data-closable", "1");
        renderTestState("listing", null);
        ipcRenderer.invoke("settings:list-test-patches", code).then((res) => {
          if (res && res.ok) {
            const patches = (res.patches || []).filter((p) => p && p.hasAsset);
            if (patches.length > 0) renderTestState("select", { patches });
            else renderTestState("empty", { message: "Gitee \u6682\u65E0\u5E26\u8865\u4E01\u5305\u7684 -test \u6D4B\u8BD5\u7248" });
          } else {
            renderTestState("error", { message: res && res.message || "\u68C0\u6D4B\u5931\u8D25" });
          }
        }).catch((err) => {
          renderTestState("error", { message: "\u68C0\u6D4B\u5931\u8D25: " + (err && err.message || err) });
        });
      }
      function closeTestPatchWizard() {
        if (_testWizardModal) {
          _testWizardModal.remove();
          _testWizardModal = null;
        }
        if (_testProgHandler) {
          ipcRenderer.removeListener("settings:patch-progress", _testProgHandler);
          _testProgHandler = null;
        }
      }
      function renderTestState(state, info) {
        const modal = _testWizardModal;
        if (!modal) return;
        const body = modal.querySelector("#fntv-test-body");
        if (!body) return;
        const closable = state === "listing" || state === "select" || state === "empty" || state === "error";
        modal.setAttribute("data-closable", closable ? "1" : "0");
        body.innerHTML = "";
        if (state === "listing") {
          body.appendChild(spinnerEl());
          body.appendChild(centerText("\u6B63\u5728\u68C0\u6D4B\u6D4B\u8BD5\u8865\u4E01\u5217\u8868\u2026", "14px", "var(--fnos-ui-text)", "margin-top:14px;font-weight:600;"));
          return;
        }
        if (state === "empty") {
          body.appendChild(centerText("\u{1F4ED}", "24px", "var(--fnos-ui-muted)", "margin-bottom:6px;"));
          body.appendChild(centerText("\u6682\u65E0\u53EF\u7528\u6D4B\u8BD5\u8865\u4E01", "15px", "var(--fnos-ui-text)", "font-weight:700;margin-bottom:6px;"));
          body.appendChild(centerText(info && info.message || "Gitee \u4E0A\u672A\u53D1\u5E03\u5E26\u8865\u4E01\u5305\u7684 -test \u7248\u672C", "11.5px", "var(--fnos-ui-muted)", "opacity:.8;margin-bottom:16px;"));
          body.appendChild(actionRow([{ label: "\u5173\u95ED", primary: true, onClick: () => closeTestPatchWizard() }]));
          return;
        }
        if (state === "error") {
          body.appendChild(centerText("\u26A0", "24px", "#ff7a7a", "font-weight:800;margin-bottom:6px;"));
          body.appendChild(centerText("\u51FA\u9519\u4E86", "15px", "var(--fnos-ui-text)", "font-weight:700;margin-bottom:8px;"));
          body.appendChild(centerText(info && info.message || "\u672A\u77E5\u9519\u8BEF", "12px", "var(--fnos-ui-muted)", "opacity:.85;line-height:1.6;margin-bottom:16px;word-break:break-word;"));
          body.appendChild(actionRow([
            // [lc-642] 重试 = 同一 360px 弹窗内回 unlock(重新输入解锁码),
            //   不再关弹窗跳 300px 解锁码小弹窗(用户反馈弹窗大小应一致)
            { label: "\u91CD\u8BD5", primary: false, onClick: () => {
              (async () => {
                closeTestPatchWizard();
                const code = await promptUnlockCode();
                if (code !== null) openTestPatchWizard(code);
              })();
            } },
            { label: "\u5173\u95ED", primary: true, onClick: () => closeTestPatchWizard() }
          ]));
          return;
        }
        if (state === "select") {
          const patches = info && info.patches || [];
          _testSelectedVersion = patches.length ? patches[0].version : null;
          body.appendChild(centerText("\u{1F527} \u5F00\u53D1\u8005\u6D4B\u8BD5\u8865\u4E01", "16px", "var(--fnos-ui-pill-text)", "font-weight:800;margin-bottom:4px;"));
          body.appendChild(centerText("\u9009\u62E9\u8981\u5E94\u7528\u7684\u6D4B\u8BD5\u7248\u672C", "11.5px", "var(--fnos-ui-muted)", "opacity:.8;margin-bottom:12px;"));
          const list = document.createElement("div");
          list.style.cssText = "display:flex;flex-direction:column;gap:6px;max-height:200px;overflow-y:auto;margin-bottom:14px;";
          const btns = [];
          patches.forEach((p, idx) => {
            const item = document.createElement("button");
            item.type = "button";
            item.textContent = "v" + p.version;
            item.style.cssText = "width:100%;padding:9px 12px;border-radius:9px;font-size:13px;font-weight:600;cursor:pointer;text-align:left;" + (idx === 0 ? "background:var(--fnos-ui-pill-bg)!important;color:var(--fnos-ui-pill-text);border:1px solid var(--fnos-ui-pill-border);" : "background:var(--fnos-ui-input-bg);color:var(--fnos-ui-text);border:1px solid var(--fnos-ui-border);");
            item.addEventListener("click", (e) => {
              e.stopPropagation();
              _testSelectedVersion = p.version;
              btns.forEach((b, i) => {
                const sel = i === idx;
                b.style.background = sel ? "var(--fnos-ui-pill-bg)!important" : "var(--fnos-ui-input-bg)";
                b.style.color = sel ? "var(--fnos-ui-pill-text)" : "var(--fnos-ui-text)";
                b.style.border = sel ? "1px solid var(--fnos-ui-pill-border)" : "1px solid var(--fnos-ui-border)";
              });
            });
            btns.push(item);
            list.appendChild(item);
          });
          body.appendChild(list);
          body.appendChild(actionRow([
            { label: "\u53D6\u6D88", primary: false, onClick: () => closeTestPatchWizard() },
            { label: "\u7ACB\u5373\u5E94\u7528", primary: true, onClick: () => startTestApply() }
          ]));
          return;
        }
        if (state === "downloading" || state === "applying" || state === "done") {
          const pct = info && typeof info.percent === "number" ? info.percent : -1;
          const track = document.createElement("div");
          track.style.cssText = "height:8px;border-radius:6px;background:var(--fnos-ui-input-bg);overflow:hidden;margin:6px 0 8px;";
          const fill = document.createElement("div");
          const done = state === "done";
          const indeterminate = pct < 0 && !done;
          fill.style.cssText = "height:100%;border-radius:6px;transition:width .25s;background:var(--fnos-ui-pill-bg)!important;" + (done ? "width:100%;" : indeterminate ? "width:40%;animation:fnosPatchIndet 1.1s infinite ease-in-out;" : `width:${pct}%;`);
          track.appendChild(fill);
          body.appendChild(track);
          const pctText = state === "downloading" ? pct >= 0 ? `\u6B63\u5728\u4E0B\u8F7D\u2026 ${pct}%` : "\u6B63\u5728\u4E0B\u8F7D\u2026" : state === "applying" ? "\u6B63\u5728\u5E94\u7528\u8865\u4E01\u2026" : "\u2713 \u6D4B\u8BD5\u8865\u4E01\u5DF2\u5E94\u7528";
          body.appendChild(centerText(pctText, "13px", done ? "var(--fnos-ui-accent)" : "var(--fnos-ui-text)", "font-weight:600;margin-bottom:4px;"));
          if (indeterminate || pct >= 0) {
            const sub = document.createElement("div");
            sub.style.cssText = "font-size:10.5px;color:var(--fnos-ui-muted);opacity:.7;";
            if (info && info.total && info.total > 0) {
              const fmt2 = (n) => (n / 1024).toFixed(0) + " KB";
              sub.textContent = `${fmt2(info.loaded || 0)} / ${fmt2(info.total)}`;
            } else {
              sub.textContent = done ? "\u5373\u5C06\u91CD\u542F\u5E94\u7528\u4F7F\u8865\u4E01\u751F\u6548" : "\u4E0B\u8F7D\u4E2D\uFF0C\u8BF7\u7A0D\u5019\u2026";
            }
            body.appendChild(sub);
          }
          if (done) {
            body.appendChild(centerText("\u5E94\u7528\u5373\u5C06\u91CD\u542F / \u91CD\u8F7D\u2026", "11px", "var(--fnos-ui-muted)", "opacity:.7;margin-top:6px;"));
          }
          return;
        }
      }
      function startTestApply() {
        const code = _lastTestCode;
        const version = _testSelectedVersion;
        if (!version) {
          renderTestState("error", { message: "\u672A\u9009\u62E9\u6D4B\u8BD5\u7248\u672C" });
          return;
        }
        renderTestState("downloading", { percent: 0, message: "\u6B63\u5728\u4E0B\u8F7D\u2026" });
        _testProgHandler = (_e, p) => {
          if (!p) return;
          if (p.phase === "downloading" || p.phase === "applying" || p.phase === "done") {
            renderTestState(p.phase, p);
          } else if (p.phase === "error") {
            renderTestState("error", { message: p.message || "\u5E94\u7528\u5931\u8D25" });
          }
        };
        ipcRenderer.on("settings:patch-progress", _testProgHandler);
        ipcRenderer.invoke("settings:apply-test-patch", code, version).then((res) => {
          if (_testProgHandler) {
            ipcRenderer.removeListener("settings:patch-progress", _testProgHandler);
            _testProgHandler = null;
          }
          if (res && res.ok) {
            renderTestState("done", res);
          } else {
            renderTestState("error", { message: res && res.message || "\u5E94\u7528\u5931\u8D25" });
          }
        }).catch((err) => {
          if (_testProgHandler) {
            ipcRenderer.removeListener("settings:patch-progress", _testProgHandler);
            _testProgHandler = null;
          }
          renderTestState("error", { message: "\u5E94\u7528\u5931\u8D25: " + (err && err.message || err) });
        });
      }
      function centerText(text, size, color, extra = "") {
        const d = document.createElement("div");
        d.textContent = text;
        d.style.cssText = `font-size:${size};color:${color};${extra}`;
        return d;
      }
      function actionRow(actions) {
        const row = document.createElement("div");
        row.style.cssText = "display:flex;gap:8px;";
        for (const a of actions) {
          const b = mkBtn(a.label, !a.primary);
          b.style.flex = "1";
          if (a.primary) {
            b.style.cssText = "flex:1;padding:9px 0;border:none;border-radius:9px;font-size:13px;font-weight:700;cursor:pointer;background:linear-gradient(135deg,#8a6dd6,#6b4ec8)!important;color:#fff!important;border:1px solid rgba(255,255,255,.28)!important;box-shadow:0 4px 14px rgba(107,78,200,.38);letter-spacing:.3px;";
          } else {
            b.style.padding = "9px 12px";
          }
          b.addEventListener("click", (e) => {
            e.stopPropagation();
            a.onClick();
          });
          row.appendChild(b);
        }
        return row;
      }
      function spinnerEl() {
        const s = document.createElement("div");
        s.style.cssText = "width:30px;height:30px;margin:2px auto 0;border-radius:50%;border:3px solid var(--fnos-ui-border);border-top-color:var(--fnos-ui-pill-bg);animation:fnosPatchSpin .8s linear infinite;";
        return s;
      }
      if (!document.getElementById("fntv-patch-kf")) {
        const st = document.createElement("style");
        st.id = "fntv-patch-kf";
        st.textContent = "@keyframes fnosPatchSpin{to{transform:rotate(360deg)}}@keyframes fnosPatchIndet{0%{margin-left:0}50%{margin-left:55%}100%{margin-left:0}}";
        document.head.appendChild(st);
      }
      const sec2 = section("\u64AD\u653E\u5668");
      const secBody2 = sec2.body;
      const playerCols = document.createElement("div");
      playerCols.style.cssText = "display:grid;grid-template-columns:repeat(auto-fit,minmax(248px,1fr));gap:16px;margin-top:4px;";
      const colMpv = document.createElement("div");
      colMpv.style.cssText = "min-width:0;display:flex;flex-direction:column;gap:8px;";
      const colPot = document.createElement("div");
      colPot.style.cssText = "min-width:0;display:flex;flex-direction:column;gap:8px;padding-left:16px;border-left:1px solid var(--fnos-ui-border2);";
      const subHead = (text) => {
        const d = document.createElement("div");
        d.textContent = text;
        d.style.cssText = "font-size:10px;font-weight:700;text-transform:uppercase;letter-spacing:1px;color:var(--fnos-ui-sec);margin-bottom:2px;";
        return d;
      };
      colMpv.appendChild(subHead("MPV"));
      colPot.appendChild(subHead("PotPlayer"));
      playerCols.appendChild(colMpv);
      playerCols.appendChild(colPot);
      secBody2.appendChild(playerCols);
      const mpvLabel = document.createElement("div");
      mpvLabel.textContent = t("MPV \u8DEF\u5F84\uFF08\u7559\u7A7A\u5219\u4F7F\u7528\u5E94\u7528\u5185\u7F6E\uFF09");
      mpvLabel.style.cssText = "color:var(--fnos-ui-muted);font-size:11.5px;margin:0 0 5px;";
      colMpv.appendChild(mpvLabel);
      const mpvPath = document.createElement("div");
      mpvPath.id = "fnos-mpv-path";
      mpvPath.style.cssText = "font-size:10.5px;color:var(--fnos-ui-muted2);word-break:break-all;margin-bottom:7px;min-height:28px;max-height:72px;overflow-y:auto;padding:6px 9px;background:var(--fnos-ui-input-bg);border-radius:7px;border:1px solid var(--fnos-ui-border);line-height:1.5;";
      mpvPath.textContent = t("\u5E94\u7528\u5185\u7F6E\uFF08\u5DF2\u968F\u5B89\u88C5\u5305\u5206\u53D1\uFF0C\u65E0\u9700\u672C\u673A\u5B89\u88C5\uFF09");
      colMpv.appendChild(mpvPath);
      const mpvBtns = document.createElement("div");
      mpvBtns.style.cssText = "display:flex;gap:6px;";
      const pickBtn = mkBtn("\u9009\u62E9\u6587\u4EF6", true);
      const clearBtn = mkBtn("\u6E05\u7A7A", true);
      const iccToggleBtn = mkBtn("ICC \u6821\u8272\uFF1A\u5F00", true);
      iccToggleBtn.style.fontWeight = "600";
      iccToggleBtn.style.color = "var(--fnos-ui-accent)";
      mpvBtns.appendChild(pickBtn);
      mpvBtns.appendChild(clearBtn);
      mpvBtns.appendChild(iccToggleBtn);
      colMpv.appendChild(mpvBtns);
      pickBtn.addEventListener("click", async (e) => {
        e.stopPropagation();
        const p = await ipcRenderer.invoke("settings:pick-mpv-path");
        if (p) mpvPath.textContent = p;
      });
      clearBtn.addEventListener("click", async (e) => {
        e.stopPropagation();
        await ipcRenderer.invoke("settings:clear-mpv-path");
        mpvPath.textContent = t("\u5E94\u7528\u5185\u7F6E\uFF08\u5DF2\u968F\u5B89\u88C5\u5305\u5206\u53D1\uFF0C\u65E0\u9700\u672C\u673A\u5B89\u88C5\uFF09");
      });
      const shaderLabel = document.createElement("div");
      shaderLabel.textContent = t("\u9ED8\u8BA4 MPV \u7740\u8272\u5668");
      shaderLabel.style.cssText = "color:var(--fnos-ui-muted);font-size:11.5px;margin:12px 0 5px;";
      colMpv.appendChild(shaderLabel);
      const shaderSel = document.createElement("select");
      shaderSel.id = "fnos-mpv-shader";
      shaderSel.style.cssText = "width:100%;font-size:12px;color:var(--fnos-ui-text);background:var(--fnos-ui-input-bg);border:1px solid var(--fnos-ui-border);border-radius:7px;padding:6px 8px;cursor:pointer;";
      const shaderOptions = [
        ["off", "\u9ED8\u8BA4\u4E0D\u751F\u6548\u4EFB\u4F55\u7740\u8272\u5668"],
        ["a", "\u6A21\u5F0FA\uFF08\u5927\u591A\u65701080p\u52A8\u753B\uFF09"],
        ["b", "\u6A21\u5F0FB\uFF08\u5927\u591A\u6570720p\u52A8\u753B\uFF09"],
        ["aa", "\u6A21\u5F0FA+A\uFF08\u9AD8\u8D28\u91CF1080p\uFF09"],
        ["bb", "\u6A21\u5F0FB+B\uFF08\u9AD8\u8D28\u91CF720p\uFF09"],
        ["lite", "\u8F7B\u91CF\u6A21\u5F0F\uFF08\u4F4E\u914D\u7F6E\u8BBE\u5907\uFF09"],
        ["denoise", "\u4EC5\u964D\u566A"],
        ["real", "\u771F\u5B9E\u7CFB\uFF08\u771F\u4EBA/\u7EAA\u5F55\u7247\uFF09"],
        ["cinema", "\u7535\u5F71\u611F"],
        ["ultra", "\u5168\u589E\u5F3A\uFF08\u6781\u81F4\u753B\u8D28\uFF09"]
      ];
      shaderOptions.forEach(([k, label]) => {
        const o = document.createElement("option");
        o.value = k;
        o.textContent = label;
        shaderSel.appendChild(o);
      });
      colMpv.appendChild(shaderSel);
      const applyShaderConfig = () => {
        var _a, _b;
        const iccOn = (_b = (_a = iccToggleBtn.textContent) == null ? void 0 : _a.includes("\u5F00")) != null ? _b : false;
        ipcRenderer.invoke("settings:set-mpv-shader-config", { shader: shaderSel.value, icc: iccOn }).catch((err) => log("set-mpv-shader-config failed", err));
      };
      const renderIccBtn = (on) => {
        iccToggleBtn.textContent = on ? "ICC \u6821\u8272\uFF1A\u5F00" : "ICC \u6821\u8272\uFF1A\u5173";
        iccToggleBtn.style.color = on ? "var(--fnos-ui-accent)" : "var(--fnos-ui-muted2)";
      };
      shaderSel.addEventListener("change", applyShaderConfig);
      iccToggleBtn.addEventListener("click", (e) => {
        var _a, _b;
        e.stopPropagation();
        const nowOn = !((_b = (_a = iccToggleBtn.textContent) == null ? void 0 : _a.includes("\u5F00")) != null ? _b : false);
        renderIccBtn(nowOn);
        applyShaderConfig();
      });
      const potLabel = document.createElement("div");
      potLabel.textContent = t("PotPlayer \u8DEF\u5F84\uFF08\u7559\u7A7A\u5219\u4F7F\u7528\u5E94\u7528\u5185\u7F6E\uFF09");
      potLabel.style.cssText = "color:var(--fnos-ui-muted);font-size:11.5px;margin:0 0 5px;";
      colPot.appendChild(potLabel);
      const potPathEl = document.createElement("div");
      potPathEl.id = "fnos-pot-path";
      potPathEl.style.cssText = "font-size:10.5px;color:var(--fnos-ui-muted2);word-break:break-all;margin-bottom:7px;min-height:28px;max-height:72px;overflow-y:auto;padding:6px 9px;background:var(--fnos-ui-input-bg);border-radius:7px;border:1px solid var(--fnos-ui-border);line-height:1.5;";
      potPathEl.textContent = t("\u5E94\u7528\u5185\u7F6E\uFF08\u5DF2\u968F\u5B89\u88C5\u5305\u5206\u53D1\uFF0C\u65E0\u9700\u672C\u673A\u5B89\u88C5\uFF09");
      colPot.appendChild(potPathEl);
      const potBtns = document.createElement("div");
      potBtns.style.cssText = "display:flex;gap:6px;";
      const pickPotBtn = mkBtn("\u9009\u62E9\u6587\u4EF6", true);
      const clearPotBtn = mkBtn("\u6E05\u7A7A", true);
      potBtns.appendChild(pickPotBtn);
      potBtns.appendChild(clearPotBtn);
      colPot.appendChild(potBtns);
      pickPotBtn.addEventListener("click", async (e) => {
        e.stopPropagation();
        const p = await ipcRenderer.invoke("settings:pick-pot-path");
        if (p) potPathEl.textContent = p;
      });
      clearPotBtn.addEventListener("click", async (e) => {
        e.stopPropagation();
        await ipcRenderer.invoke("settings:clear-pot-path");
        potPathEl.textContent = t("\u5E94\u7528\u5185\u7F6E\uFF08\u5DF2\u968F\u5B89\u88C5\u5305\u5206\u53D1\uFF0C\u65E0\u9700\u672C\u673A\u5B89\u88C5\uFF09");
      });
      const defLabel = document.createElement("div");
      defLabel.textContent = t("\u9ED8\u8BA4\u64AD\u653E\u5668\uFF08\u76F4\u63A5\u64AD\u653E\u65F6\u4F7F\u7528\uFF09");
      defLabel.style.cssText = "color:var(--fnos-ui-muted);font-size:11.5px;margin:10px 0 5px;";
      colPot.appendChild(defLabel);
      const defGrid = document.createElement("div");
      defGrid.style.cssText = "display:grid;grid-template-columns:repeat(2,1fr);gap:5px;";
      const defModes = [["mpv", "\u5185\u7F6E MPV"], ["potplayer", "PotPlayer"]];
      const defEls = [];
      defModes.forEach(([mode, text]) => {
        const b = mkBtn(text);
        b.dataset.dmode = mode;
        b.addEventListener("click", (e) => {
          e.stopPropagation();
          overlay._defaultPlayer = mode;
          refreshDefaultPlayer();
          ipcRenderer.invoke("settings:set-default-player", mode).catch((err) => log("set-default-player failed", err));
        });
        defGrid.appendChild(b);
        defEls.push(b);
      });
      colPot.appendChild(defGrid);
      const refreshDefaultPlayer = () => {
        const cur = overlay._defaultPlayer || "mpv";
        defEls.forEach((b) => {
          const on = b.dataset.dmode === cur;
          b.style.background = on ? "var(--fnos-ui-btn-hover2)!important" : "var(--fnos-ui-btn-bg2)!important";
          b.style.borderColor = on ? "var(--fnos-ui-accent)!important" : "var(--fnos-ui-border3)";
        });
      };
      const sec3 = section("\u9000\u51FA\u884C\u4E3A");
      const secBody3 = sec3.body;
      secBody3.style.cssText = "padding:10px 12px;flex:1 1 auto;display:flex;flex-direction:column;";
      const secLang = section("\u8BED\u8A00 / Language");
      const langRow = document.createElement("div");
      langRow.style.cssText = "display:flex;align-items:center;justify-content:space-between;padding:8px 6px;gap:10px;";
      const langLabel = document.createElement("span");
      langLabel.textContent = t("\u754C\u9762\u8BED\u8A00 / Interface language");
      langLabel.style.cssText = "color:var(--fnos-ui-text);font-weight:500;white-space:nowrap;";
      const langSeg = document.createElement("div");
      langSeg.id = "fnos-ui-lang";
      langSeg.setAttribute("role", "radiogroup");
      langSeg.setAttribute("aria-label", t("\u754C\u9762\u8BED\u8A00 / Interface language"));
      langSeg.style.cssText = "display:inline-flex;background:var(--fnos-ui-input-bg);border-radius:9px;padding:3px;gap:2px;flex-shrink:0;";
      const langOpts = [["zh", "\u7B80\u4F53\u4E2D\u6587"], ["en", "English"]];
      const langBtns = [];
      langOpts.forEach(([v, label]) => {
        const b = document.createElement("button");
        b.type = "button";
        b.textContent = label;
        b.dataset.lang = v;
        b.style.cssText = "border:none;cursor:pointer;font-size:11.5px;font-weight:600;padding:5px 12px;border-radius:7px;background:transparent;color:var(--fnos-ui-btn-text);transition:all .15s;white-space:nowrap;";
        b.addEventListener("click", (e) => {
          e.stopPropagation();
          if (v !== getLang()) {
            setLang(v);
            location.reload();
          }
        });
        langSeg.appendChild(b);
        langBtns.push(b);
      });
      const refreshLangSeg = () => {
        const cur = getLang();
        langBtns.forEach((b) => {
          const on = b.dataset.lang === cur;
          b.style.background = on ? "var(--fnos-ui-accent)" : "transparent";
          b.style.color = on ? "#fff" : "var(--fnos-ui-btn-text)";
        });
      };
      refreshLangSeg();
      const langHint = document.createElement("div");
      langHint.textContent = t("\u5207\u6362\u540E\u81EA\u52A8\u5237\u65B0\u9875\u9762\u751F\u6548\uFF08\u4EC5\u5F71\u54CD Fntv-Plus \u6CE8\u5165\u7684\u754C\u9762\u6587\u6848\uFF09");
      langHint.style.cssText = "font-size:10.5px;color:var(--fnos-ui-muted2);line-height:1.5;padding:0 6px 6px;";
      langRow.appendChild(langLabel);
      langRow.appendChild(langSeg);
      secLang.body.appendChild(langRow);
      secLang.body.appendChild(langHint);
      const exitModes = [["direct", "\u76F4\u63A5\u9000\u51FA"], ["minimize", "\u6700\u5C0F\u5316\u5230\u6258\u76D8"], ["ask", "\u6BCF\u6B21\u8BE2\u95EE"]];
      const exitEls = [];
      const exitGrid = document.createElement("div");
      exitGrid.style.cssText = "display:grid;grid-template-columns:repeat(3,1fr);gap:5px;";
      exitModes.forEach(([mode, text]) => {
        const b = mkBtn(text);
        b.dataset.mode = mode;
        b.addEventListener("click", (e) => {
          e.stopPropagation();
          overlay._exitMode = mode;
          refreshExit();
          ipcRenderer.invoke("settings:set-exit-mode", mode).catch((err) => log("set-exit-mode failed", err));
        });
        exitGrid.appendChild(b);
        exitEls.push(b);
      });
      secBody3.appendChild(exitGrid);
      const loginBgWrap = document.createElement("div");
      loginBgWrap.style.cssText = "margin-top:12px;padding-top:10px;border-top:1px solid var(--fnos-ui-border2);";
      const loginBgLabel = document.createElement("div");
      loginBgLabel.textContent = t("\u767B\u5F55\u9875\u80CC\u666F\u56FE");
      loginBgLabel.style.cssText = "font-size:10.5px;font-weight:600;color:var(--fnos-ui-sec);margin-bottom:8px;";
      loginBgWrap.appendChild(loginBgLabel);
      const loginBgBtns = document.createElement("div");
      loginBgBtns.style.cssText = "display:flex;gap:6px;";
      const pickLoginBgBtn = mkBtn("\u81EA\u5B9A\u4E49\u767B\u5F55\u9875\u9762\u80CC\u666F\u56FE", true);
      const clearLoginBgBtn = mkBtn("\u6E05\u7A7A", true);
      loginBgBtns.appendChild(pickLoginBgBtn);
      loginBgBtns.appendChild(clearLoginBgBtn);
      loginBgWrap.appendChild(loginBgBtns);
      pickLoginBgBtn.addEventListener("click", async (e) => {
        e.stopPropagation();
        const p = await ipcRenderer.invoke("settings:pick-login-bg");
        if (p) applyLoginBgVar(p);
      });
      clearLoginBgBtn.addEventListener("click", async (e) => {
        e.stopPropagation();
        await ipcRenderer.invoke("settings:clear-login-bg");
        applyLoginBgVar("");
      });
      secBody3.appendChild(loginBgWrap);
      const secBili = section("B\u7AD9\u5F39\u5E55");
      const secBodyBili = secBili.body;
      const biliStatus = document.createElement("div");
      biliStatus.style.cssText = "font-size:11.5px;color:var(--fnos-ui-warn);margin-bottom:8px;";
      secBodyBili.appendChild(biliStatus);
      const biliFold = mkFold("\u767B\u5F55\u4E0E Cookie\u3001\u805A\u5408\u9608\u503C");
      const biliFoldBody = biliFold.body;
      const biliBtns = document.createElement("div");
      biliBtns.style.cssText = "display:flex;gap:6px;margin-top:6px;";
      const scanBtn = mkBtn("\u626B\u7801\u767B\u5F55", true);
      const logoutBiliBtn = mkBtn("\u9000\u51FA\u767B\u5F55", true);
      const saveBiliCookieBtn = mkBtn("\u4FDD\u5B58 Cookie", true);
      biliBtns.appendChild(scanBtn);
      biliBtns.appendChild(logoutBiliBtn);
      biliBtns.appendChild(saveBiliCookieBtn);
      biliFoldBody.appendChild(biliBtns);
      const biliManualWrap = document.createElement("div");
      biliManualWrap.style.cssText = "margin-top:8px;";
      const biliManualLabel = document.createElement("div");
      biliManualLabel.textContent = t("\u624B\u52A8\u7C98\u8D34 Cookie\uFF08B\u7AD9\u98CE\u63A7/\u626B\u7801\u5931\u6548\u65F6\u7528\uFF09");
      biliManualLabel.style.cssText = "font-size:10.5px;color:var(--fnos-ui-muted);margin-bottom:4px;";
      biliManualWrap.appendChild(biliManualLabel);
      const biliManualTa = document.createElement("input");
      biliManualTa.type = "text";
      biliManualTa.placeholder = t("\u7C98\u8D34\u6D4F\u89C8\u5668\u91CC B\u7AD9\u7684 Cookie \u5B57\u7B26\u4E32\uFF08\u542B SESSDATA \u7B49\uFF09");
      biliManualTa.style.cssText = "width:100%;height:32px;font-size:10.5px;color:var(--fnos-ui-text);background:var(--fnos-ui-input-bg);border:1px solid var(--fnos-ui-border);border-radius:7px;padding:6px 8px;box-sizing:border-box;";
      biliManualWrap.appendChild(biliManualTa);
      biliFoldBody.appendChild(biliManualWrap);
      const biliSearchRow = document.createElement("div");
      biliSearchRow.style.cssText = "display:flex;justify-content:space-between;align-items:center;padding:8px 6px;margin-top:4px;cursor:pointer;border-radius:6px;transition:background .12s;";
      biliSearchRow.onmouseenter = () => {
        biliSearchRow.style.background = "var(--fnos-ui-row-hover)";
      };
      biliSearchRow.onmouseleave = () => {
        biliSearchRow.style.background = "transparent";
      };
      const biliSearchLabel = document.createElement("span");
      biliSearchLabel.textContent = t("\u542F\u7528 MPV B\u7AD9\u5F39\u5E55\u641C\u7D22");
      biliSearchLabel.style.cssText = "color:var(--fnos-ui-text);font-weight:500;";
      const swMpvBiliSearch = document.createElement("input");
      swMpvBiliSearch.type = "checkbox";
      swMpvBiliSearch.style.cssText = "width:38px;height:21px;cursor:pointer;accent-color:var(--fnos-ui-accent);";
      biliSearchRow.appendChild(biliSearchLabel);
      biliSearchRow.appendChild(swMpvBiliSearch);
      secBodyBili.appendChild(biliSearchRow);
      secBodyBili.appendChild(biliFold.fold);
      swMpvBiliSearch.addEventListener("change", () => {
        ipcRenderer.invoke("settings:set-mpv-bili-search-enabled", swMpvBiliSearch.checked).catch((err) => log("set-mpv-bili-search-enabled failed", err));
      });
      const aggRow = document.createElement("div");
      aggRow.style.cssText = "display:flex;justify-content:space-between;align-items:center;padding:8px 6px;margin-top:4px;gap:10px;";
      const aggLabel = document.createElement("span");
      aggLabel.textContent = t("\u5F39\u5E55\u805A\u5408\u9608\u503C\uFF08\u5355\u89C6\u9891\u5F39\u5E55\u5C11\u4E8E\u6B64\u6570\u5219\u5408\u5E76\u591A\u4E2A\u6E90\uFF09");
      aggLabel.style.cssText = "color:var(--fnos-ui-text);font-weight:500;font-size:12.5px;flex:1;line-height:1.4;";
      const aggInput = document.createElement("input");
      aggInput.type = "number";
      aggInput.min = "0";
      aggInput.step = "100";
      aggInput.placeholder = "1500";
      aggInput.style.cssText = "width:90px;padding:5px 8px;border-radius:7px;border:1px solid var(--fnos-ui-border);background:var(--fnos-input-bg);color:var(--fnos-ui-text);font-size:13px;text-align:center;";
      aggRow.appendChild(aggLabel);
      aggRow.appendChild(aggInput);
      biliFoldBody.appendChild(aggRow);
      aggInput.addEventListener("change", () => {
        const v = parseInt(aggInput.value, 10);
        ipcRenderer.invoke("settings:set-mpv-bili-aggregate-threshold", isNaN(v) ? 0 : v).catch((err) => log("set-mpv-bili-aggregate-threshold failed", err));
      });
      const secBangumi = section("Bangumi \u767B\u5F55");
      const secBodyBangumi = secBangumi.body;
      let bangumiReal = "";
      const maskBangumi = (t2) => "*".repeat(Math.max(0, t2.length));
      const bangumiHintTop = document.createElement("div");
      bangumiHintTop.style.cssText = "font-size:11.5px;color:var(--fnos-ui-sub);margin-bottom:8px;line-height:1.5;";
      bangumiHintTop.textContent = t("\u586B\u5165\u4F60\u7684 Bangumi Access Token \u4EE5\u542F\u7528 Bangumi \u5173\u8054\u529F\u80FD\u3002");
      secBodyBangumi.appendChild(bangumiHintTop);
      const bangumiInput = document.createElement("input");
      bangumiInput.type = "text";
      bangumiInput.placeholder = t("\u7C98\u8D34 Bangumi Access Token");
      bangumiInput.style.cssText = "width:100%;height:32px;font-size:11px;color:var(--fnos-ui-text);background:var(--fnos-ui-input-bg);border:1px solid var(--fnos-ui-border);border-radius:7px;padding:6px 8px;box-sizing:border-box;";
      secBodyBangumi.appendChild(bangumiInput);
      bangumiInput.addEventListener("focus", () => {
        if (bangumiInput.readOnly) {
          bangumiInput.readOnly = false;
          bangumiInput.value = "";
        }
      });
      bangumiInput.addEventListener("blur", () => {
        if (bangumiInput.value.trim() === "" && bangumiReal) {
          bangumiInput.value = maskBangumi(bangumiReal);
          bangumiInput.readOnly = true;
        }
      });
      const bangumiBtns = document.createElement("div");
      bangumiBtns.style.cssText = "display:flex;gap:6px;margin-top:8px;";
      const saveBangumiBtn = mkBtn("\u4FDD\u5B58", true);
      const clearBangumiBtn = mkBtn("\u6E05\u9664", true);
      bangumiBtns.appendChild(saveBangumiBtn);
      bangumiBtns.appendChild(clearBangumiBtn);
      secBodyBangumi.appendChild(bangumiBtns);
      const bangumiStatus = document.createElement("div");
      bangumiStatus.style.cssText = "font-size:11px;color:var(--fnos-ui-sub);margin-top:6px;min-height:14px;";
      secBodyBangumi.appendChild(bangumiStatus);
      const bangumiSyncRow = document.createElement("div");
      bangumiSyncRow.style.cssText = "display:flex;justify-content:space-between;align-items:center;padding:8px 6px;margin-top:4px;cursor:pointer;border-radius:6px;transition:background .12s;";
      bangumiSyncRow.onmouseenter = () => {
        bangumiSyncRow.style.background = "var(--fnos-ui-row-hover)";
      };
      bangumiSyncRow.onmouseleave = () => {
        bangumiSyncRow.style.background = "transparent";
      };
      const bangumiSyncLabel = document.createElement("span");
      bangumiSyncLabel.textContent = t("\u542F\u7528 Bangumi \u96C6\u6570\u540C\u6B65");
      bangumiSyncLabel.style.cssText = "color:var(--fnos-ui-text);font-weight:500;";
      const swBangumiSync = document.createElement("input");
      swBangumiSync.type = "checkbox";
      swBangumiSync.style.cssText = "width:38px;height:21px;cursor:pointer;accent-color:var(--fnos-ui-accent);";
      bangumiSyncRow.appendChild(bangumiSyncLabel);
      bangumiSyncRow.appendChild(swBangumiSync);
      secBodyBangumi.appendChild(bangumiSyncRow);
      swBangumiSync.addEventListener("change", () => {
        ipcRenderer.invoke("settings:set-bangumi-sync-enabled", swBangumiSync.checked).catch((err) => log("set-bangumi-sync-enabled failed", err));
      });
      const bangumiThrRow = document.createElement("div");
      bangumiThrRow.style.cssText = "display:flex;justify-content:space-between;align-items:center;padding:8px 6px;border-radius:6px;transition:background .12s;";
      const bangumiThrLabel = document.createElement("span");
      bangumiThrLabel.textContent = t("\u540C\u6B65\u9608\u503C\uFF08\u64AD\u653E\u8FDB\u5EA6 %\uFF09");
      bangumiThrLabel.style.cssText = "color:var(--fnos-ui-text);font-weight:500;font-size:11.5px;";
      const bangumiThresholdInput = document.createElement("input");
      bangumiThresholdInput.type = "number";
      bangumiThresholdInput.min = "1";
      bangumiThresholdInput.max = "100";
      bangumiThresholdInput.style.cssText = "width:56px;height:26px;font-size:11px;color:var(--fnos-ui-text);background:var(--fnos-ui-input-bg);border:1px solid var(--fnos-ui-border);border-radius:6px;padding:2px 6px;box-sizing:border-box;text-align:center;";
      bangumiThrRow.appendChild(bangumiThrLabel);
      bangumiThrRow.appendChild(bangumiThresholdInput);
      secBodyBangumi.appendChild(bangumiThrRow);
      bangumiThresholdInput.addEventListener("change", () => {
        const v = Number(bangumiThresholdInput.value) || 80;
        ipcRenderer.invoke("settings:set-bangumi-sync-threshold", v).catch((err) => log("set-bangumi-sync-threshold failed", err));
      });
      const bangumiHintBottom = document.createElement("div");
      bangumiHintBottom.style.cssText = "font-size:10.5px;color:var(--fnos-ui-muted);margin-top:10px;line-height:1.5;";
      const bangumiLink = document.createElement("a");
      bangumiLink.textContent = "https://next.bgm.tv/demo/access-token";
      bangumiLink.href = "https://next.bgm.tv/demo/access-token";
      bangumiLink.style.cssText = "color:var(--fnos-ui-sec);text-decoration:underline;cursor:pointer;";
      bangumiLink.addEventListener("click", (e) => {
        e.preventDefault();
        e.stopPropagation();
        ipcRenderer.invoke("settings:open-external", "https://next.bgm.tv/demo/access-token").catch(() => {
        });
      });
      bangumiHintBottom.appendChild(document.createTextNode("\u53EF\u5728 "));
      bangumiHintBottom.appendChild(bangumiLink);
      bangumiHintBottom.appendChild(document.createTextNode(" \u83B7\u53D6 Access Token\u3002"));
      secBodyBangumi.appendChild(bangumiHintBottom);
      saveBangumiBtn.addEventListener("click", async (e) => {
        e.stopPropagation();
        let token;
        if (bangumiInput.readOnly) {
          token = bangumiReal;
        } else {
          const typed = bangumiInput.value.trim();
          token = typed === "" && bangumiReal ? bangumiReal : typed;
        }
        try {
          const r = await ipcRenderer.invoke("settings:set-bangumi-token", token);
          if (!r || r.ok !== false) {
            bangumiReal = token;
            if (token) {
              bangumiInput.value = maskBangumi(token);
              bangumiInput.readOnly = true;
              bangumiStatus.textContent = t("\u5DF2\u4FDD\u5B58 Token");
              bangumiStatus.style.color = "var(--fnos-ui-ok)";
            } else {
              bangumiInput.value = "";
              bangumiInput.readOnly = false;
              bangumiStatus.textContent = t("\u5DF2\u6E05\u9664 Token");
              bangumiStatus.style.color = "var(--fnos-ui-warn)";
            }
          } else {
            bangumiStatus.textContent = t("\u4FDD\u5B58\u5931\u8D25");
            bangumiStatus.style.color = "var(--fnos-ui-warn)";
          }
        } catch {
          bangumiStatus.textContent = t("\u4FDD\u5B58\u5931\u8D25");
          bangumiStatus.style.color = "var(--fnos-ui-warn)";
        }
      });
      clearBangumiBtn.addEventListener("click", async (e) => {
        e.stopPropagation();
        bangumiInput.value = "";
        bangumiInput.readOnly = false;
        bangumiReal = "";
        try {
          await ipcRenderer.invoke("settings:set-bangumi-token", "");
          bangumiStatus.textContent = t("\u5DF2\u6E05\u9664 Token");
          bangumiStatus.style.color = "var(--fnos-ui-warn)";
        } catch {
          bangumiStatus.textContent = t("\u6E05\u9664\u5931\u8D25");
          bangumiStatus.style.color = "var(--fnos-ui-warn)";
        }
      });
      const secTmdb = section("TMDB API Key");
      const secBodyTmdb = secTmdb.body;
      let tmdbReal = "";
      const maskTmdb = (t2) => "*".repeat(Math.max(0, t2.length));
      const tmdbHintTop = document.createElement("div");
      tmdbHintTop.style.cssText = "font-size:11.5px;color:var(--fnos-ui-sub);margin-bottom:8px;line-height:1.5;";
      tmdbHintTop.textContent = t("\u586B\u5165\u4F60\u7684 TMDB API Key\uFF08\u6216 v4 Read Access Token\uFF09\u4EE5\u542F\u7528\u300C\u70ED\u95E8\u5267\u66F4\u65B0\u300D\u4E2D\u7684 TMDB \u7535\u5F71/\u5267\u96C6\u6570\u636E\u6E90\u3002");
      secBodyTmdb.appendChild(tmdbHintTop);
      const tmdbInput = document.createElement("input");
      tmdbInput.type = "text";
      tmdbInput.placeholder = t("\u7C98\u8D34 TMDB API Key / Read Access Token");
      tmdbInput.style.cssText = "width:100%;height:32px;font-size:11px;color:var(--fnos-ui-text);background:var(--fnos-ui-input-bg);border:1px solid var(--fnos-ui-border);border-radius:7px;padding:6px 8px;box-sizing:border-box;";
      secBodyTmdb.appendChild(tmdbInput);
      tmdbInput.addEventListener("focus", () => {
        if (tmdbInput.readOnly) {
          tmdbInput.readOnly = false;
          tmdbInput.value = "";
        }
      });
      tmdbInput.addEventListener("blur", () => {
        if (tmdbInput.value.trim() === "" && tmdbReal) {
          tmdbInput.value = maskTmdb(tmdbReal);
          tmdbInput.readOnly = true;
        }
      });
      const tmdbBtns = document.createElement("div");
      tmdbBtns.style.cssText = "display:flex;gap:6px;margin-top:8px;";
      const saveTmdbBtn = mkBtn("\u4FDD\u5B58", true);
      const clearTmdbBtn = mkBtn("\u6E05\u9664", true);
      tmdbBtns.appendChild(saveTmdbBtn);
      tmdbBtns.appendChild(clearTmdbBtn);
      secBodyTmdb.appendChild(tmdbBtns);
      const tmdbStatus = document.createElement("div");
      tmdbStatus.style.cssText = "font-size:11px;color:var(--fnos-ui-sub);margin-top:6px;min-height:14px;";
      secBodyTmdb.appendChild(tmdbStatus);
      const tmdbHintBottom = document.createElement("div");
      tmdbHintBottom.style.cssText = "font-size:10.5px;color:var(--fnos-ui-muted);margin-top:10px;line-height:1.5;";
      const tmdbLink = document.createElement("a");
      tmdbLink.textContent = "https://www.themoviedb.org/settings/api";
      tmdbLink.href = "https://www.themoviedb.org/settings/api";
      tmdbLink.style.cssText = "color:var(--fnos-ui-sec);text-decoration:underline;cursor:pointer;";
      tmdbLink.addEventListener("click", (e) => {
        e.preventDefault();
        e.stopPropagation();
        ipcRenderer.invoke("settings:open-external", "https://www.themoviedb.org/settings/api").catch(() => {
        });
      });
      tmdbHintBottom.appendChild(document.createTextNode("\u53EF\u5728 "));
      tmdbHintBottom.appendChild(tmdbLink);
      tmdbHintBottom.appendChild(document.createTextNode(" \u514D\u8D39\u7533\u8BF7 API Key\u3002"));
      secBodyTmdb.appendChild(tmdbHintBottom);
      saveTmdbBtn.addEventListener("click", async (e) => {
        e.stopPropagation();
        let key;
        if (tmdbInput.readOnly) {
          key = tmdbReal;
        } else {
          const typed = tmdbInput.value.trim();
          key = typed === "" && tmdbReal ? tmdbReal : typed;
        }
        try {
          const r = await ipcRenderer.invoke("settings:set-tmdb-key", key);
          if (!r || r.ok !== false) {
            tmdbReal = key;
            if (key) {
              tmdbInput.value = maskTmdb(key);
              tmdbInput.readOnly = true;
              tmdbStatus.textContent = t("\u5DF2\u4FDD\u5B58 TMDB Key");
              tmdbStatus.style.color = "var(--fnos-ui-ok)";
            } else {
              tmdbInput.value = "";
              tmdbInput.readOnly = false;
              tmdbStatus.textContent = t("\u5DF2\u6E05\u9664 TMDB Key");
              tmdbStatus.style.color = "var(--fnos-ui-warn)";
            }
          } else {
            tmdbStatus.textContent = t("\u4FDD\u5B58\u5931\u8D25");
            tmdbStatus.style.color = "var(--fnos-ui-warn)";
          }
        } catch {
          tmdbStatus.textContent = t("\u4FDD\u5B58\u5931\u8D25");
          tmdbStatus.style.color = "var(--fnos-ui-warn)";
        }
      });
      clearTmdbBtn.addEventListener("click", async (e) => {
        e.stopPropagation();
        tmdbInput.value = "";
        tmdbInput.readOnly = false;
        tmdbReal = "";
        try {
          await ipcRenderer.invoke("settings:set-tmdb-key", "");
          tmdbStatus.textContent = t("\u5DF2\u6E05\u9664 TMDB Key");
          tmdbStatus.style.color = "var(--fnos-ui-warn)";
        } catch {
          tmdbStatus.textContent = t("\u6E05\u9664\u5931\u8D25");
          tmdbStatus.style.color = "var(--fnos-ui-warn)";
        }
      });
      const dcWrap = document.createElement("div");
      dcWrap.style.cssText = "margin-top:4px;";
      const dcDesc = document.createElement("div");
      dcDesc.style.cssText = "font-size:11px;color:var(--fnos-ui-sub);line-height:1.5;margin-bottom:8px;";
      dcDesc.textContent = t("\u5F00\u542F\u540E\u7528\u56FA\u5B9A IP \u8986\u76D6 DNS \u89E3\u6790\uFF0C\u7ED5\u8FC7\u6C61\u67D3\u76F4\u8FDE TMDB\uFF08\u65E0\u9700\u68AF\u5B50\uFF09\u3002IP \u6765\u81EA CheckTMDB \u9879\u76EE\uFF0CCDN \u8FB9\u7F18\u8282\u70B9\u53EF\u80FD\u53D8\u52A8\uFF0C\u53EF\u70B9\u300C\u66F4\u65B0 IP\u300D\u62C9\u53D6\u6700\u65B0\uFF0C\u6216\u624B\u52A8\u586B\u5199\u3002");
      dcWrap.appendChild(dcDesc);
      const dcRow = document.createElement("label");
      dcRow.style.cssText = "display:flex;align-items:center;gap:8px;font-size:12px;color:var(--fnos-ui-text);cursor:pointer;margin-bottom:8px;";
      const dcToggle = document.createElement("input");
      dcToggle.type = "checkbox";
      const dcToggleLabel = document.createElement("span");
      dcToggleLabel.textContent = t("\u542F\u7528\u514D\u68AF\u5B50\u76F4\u8FDE");
      dcRow.appendChild(dcToggle);
      dcRow.appendChild(dcToggleLabel);
      dcWrap.appendChild(dcRow);
      const dcIpGrid = document.createElement("div");
      dcIpGrid.style.cssText = "display:grid;grid-template-columns:1fr 1fr;gap:8px;margin-bottom:8px;";
      const dcApiInput = document.createElement("input");
      dcApiInput.type = "text";
      dcApiInput.placeholder = t("api IP\uFF08\u5982 65.8.20.79\uFF09");
      dcApiInput.style.cssText = "width:100%;height:30px;font-size:11px;color:var(--fnos-ui-text);";
      const dcImgInput = document.createElement("input");
      dcImgInput.type = "text";
      dcImgInput.placeholder = t("img IP\uFF08\u5982 65.8.20.8\uFF09");
      dcImgInput.style.cssText = "width:100%;height:30px;font-size:11px;color:var(--fnos-ui-text);";
      dcIpGrid.appendChild(dcApiInput);
      dcIpGrid.appendChild(dcImgInput);
      dcWrap.appendChild(dcIpGrid);
      const dcBtns = document.createElement("div");
      dcBtns.style.cssText = "display:flex;gap:6px;";
      const dcSaveBtn = mkBtn("\u4FDD\u5B58", true);
      const dcUpdateBtn = mkBtn("\u4ECE CheckTMDB \u66F4\u65B0 IP", true);
      dcBtns.appendChild(dcSaveBtn);
      dcBtns.appendChild(dcUpdateBtn);
      dcWrap.appendChild(dcBtns);
      const dcStatus = document.createElement("div");
      dcStatus.style.cssText = "font-size:11px;color:var(--fnos-ui-sub);margin-top:6px;min-height:14px;";
      dcWrap.appendChild(dcStatus);
      dcSaveBtn.addEventListener("click", async (e) => {
        e.stopPropagation();
        try {
          const api = dcApiInput.value.trim();
          const img = dcImgInput.value.trim();
          const r = await ipcRenderer.invoke("settings:set-tmdb-direct", {
            enabled: dcToggle.checked,
            ip: { api: api || void 0, img: img || void 0 }
          });
          if (!r || r.ok !== false) {
            dcStatus.textContent = dcToggle.checked ? "\u5DF2\u542F\u7528\u514D\u68AF\u5B50\u76F4\u8FDE" : "\u5DF2\u5173\u95ED\u514D\u68AF\u5B50\u76F4\u8FDE";
            dcStatus.style.color = "var(--fnos-ui-ok)";
          } else {
            dcStatus.textContent = t("\u4FDD\u5B58\u5931\u8D25");
            dcStatus.style.color = "var(--fnos-ui-warn)";
          }
        } catch {
          dcStatus.textContent = t("\u4FDD\u5B58\u5931\u8D25");
          dcStatus.style.color = "var(--fnos-ui-warn)";
        }
      });
      dcUpdateBtn.addEventListener("click", async (e) => {
        e.stopPropagation();
        dcStatus.textContent = t("\u6B63\u5728\u4ECE CheckTMDB \u62C9\u53D6\u6700\u65B0 IP\u2026");
        dcStatus.style.color = "var(--fnos-ui-sub)";
        try {
          const r = await ipcRenderer.invoke("tmdb:update-ip");
          if (r && r.ok) {
            if (r.api) dcApiInput.value = r.api;
            if (r.img) dcImgInput.value = r.img;
            dcStatus.textContent = "\u5DF2\u66F4\u65B0\u4E3A\u6700\u65B0 IP" + (r.api ? `\uFF08api ${r.api}\uFF09` : "");
            dcStatus.style.color = "var(--fnos-ui-ok)";
          } else {
            dcStatus.textContent = r && r.error || "\u66F4\u65B0\u5931\u8D25";
            dcStatus.style.color = "var(--fnos-ui-warn)";
          }
        } catch {
          dcStatus.textContent = t("\u66F4\u65B0\u5931\u8D25");
          dcStatus.style.color = "var(--fnos-ui-warn)";
        }
      });
      const tmdbSettingsWrap = document.createElement("div");
      tmdbSettingsWrap.appendChild(tmdbHintTop);
      tmdbSettingsWrap.appendChild(tmdbInput);
      tmdbSettingsWrap.appendChild(tmdbBtns);
      tmdbSettingsWrap.appendChild(tmdbStatus);
      tmdbSettingsWrap.appendChild(tmdbHintBottom);
      const dsHint = document.createElement("div");
      dsHint.style.cssText = "font-size:11.5px;color:var(--fnos-ui-sub);line-height:1.5;margin-bottom:8px;";
      dsHint.textContent = t("\u9009\u62E9\u300C\u70ED\u95E8\u5267\u66F4\u65B0\u300D\u6D6E\u5C42\u7684\u6570\u636E\u6E90\u3002\u8C46\u74E3\u56FD\u5185\u76F4\u8FDE\u3001\u514D Key\u3001\u96F6\u914D\u7F6E\uFF1BTMDB \u6570\u636E\u66F4\u5168\u4F46\u9700 Key \u4E14\u53EF\u80FD\u88AB\u5899\uFF08\u9700\u514D\u68AF\u5B50\u76F4\u8FDE/\u4EE3\u7406\uFF09\u3002");
      const dsSeg = document.createElement("div");
      dsSeg.style.cssText = "display:flex;gap:6px;margin-bottom:10px;";
      const mkDsBtn = (label, val) => {
        const b = document.createElement("button");
        b.type = "button";
        b.textContent = label;
        b.style.cssText = "flex:1;height:30px;font-size:12px;border-radius:7px;cursor:pointer;border:1px solid var(--fnos-ui-border);background:var(--fnos-ui-input-bg);color:var(--fnos-ui-text);";
        b.addEventListener("click", (e) => {
          e.stopPropagation();
          setDs(val);
        });
        return b;
      };
      const dsTmdbBtn = mkDsBtn("TMDB", "tmdb");
      const dsDoubanBtn = mkDsBtn("\u8C46\u74E3", "douban");
      dsSeg.appendChild(dsTmdbBtn);
      dsSeg.appendChild(dsDoubanBtn);
      const doubanHint = document.createElement("div");
      doubanHint.style.cssText = "font-size:11.5px;color:var(--fnos-ui-ok);line-height:1.5;margin-bottom:8px;";
      doubanHint.textContent = t("\u2713 \u5DF2\u9009\u8C46\u74E3\uFF1A\u56FD\u5185\u76F4\u8FDE\u3001\u514D Key\u3001\u96F6\u914D\u7F6E\uFF0C\u65E0\u9700\u4EFB\u4F55\u989D\u5916\u8BBE\u7F6E\u3002\u300C\u70ED\u95E8\u5267\u66F4\u65B0\u300D\u6D6E\u5C42\u5C06\u5C55\u793A\u8C46\u74E3\u70ED\u95E8\u5F71\u89C6\u3002");
      const reflectDs = (val) => {
        const isDouban = val === "douban";
        dsDoubanBtn.style.background = isDouban ? "var(--fnos-ui-sec)" : "var(--fnos-ui-input-bg)";
        dsDoubanBtn.style.color = isDouban ? "#fff" : "var(--fnos-ui-text)";
        dsTmdbBtn.style.background = isDouban ? "var(--fnos-ui-input-bg)" : "var(--fnos-ui-sec)";
        dsTmdbBtn.style.color = isDouban ? "var(--fnos-ui-text)" : "#fff";
        tmdbSettingsWrap.style.display = isDouban ? "none" : "";
        doubanHint.style.display = isDouban ? "" : "none";
      };
      const setDs = (val) => {
        S.hotSource = val;
        try {
          ipcRenderer.invoke("settings:set-hot-source", val).catch(() => {
          });
        } catch {
        }
        reflectDs(val);
      };
      secBodyTmdb.insertBefore(dsHint, secBodyTmdb.firstChild);
      secBodyTmdb.appendChild(dsSeg);
      secBodyTmdb.appendChild(tmdbSettingsWrap);
      secBodyTmdb.appendChild(doubanHint);
      try {
        ipcRenderer.invoke("settings:get-hot-source").then((s) => {
          S.hotSource = s === "tmdb" ? "tmdb" : "douban";
          reflectDs(S.hotSource);
        }).catch(() => {
          reflectDs(S.hotSource);
        });
      } catch {
        reflectDs(S.hotSource);
      }
      const secTmdbDirect = section("TMDB \u514D\u68AF\u5B50\u76F4\u8FDE\uFF08\u5B9E\u9A8C\uFF09");
      secTmdbDirect.el.style.gridColumn = "1 / -1";
      const secBodyTmdbDirect = secTmdbDirect.body;
      secBodyTmdbDirect.appendChild(dcWrap);
      const secDouban = section("\u8C46\u74E3\u540C\u6B65");
      secDouban.el.style.gridColumn = "1 / -1";
      const secBodyDouban = secDouban.body;
      const doubanStatus = document.createElement("div");
      doubanStatus.style.cssText = "font-size:11.5px;color:var(--fnos-ui-warn);margin-bottom:8px;";
      secBodyDouban.appendChild(doubanStatus);
      const doubanCols = document.createElement("div");
      doubanCols.style.cssText = "display:grid;grid-template-columns:repeat(auto-fit,minmax(248px,1fr));gap:16px;margin-top:8px;";
      const colLogin = document.createElement("div");
      colLogin.style.cssText = "min-width:0;display:flex;flex-direction:column;gap:8px;";
      const colWatch = document.createElement("div");
      colWatch.style.cssText = "min-width:0;display:flex;flex-direction:column;gap:8px;padding-left:16px;border-left:1px solid var(--fnos-ui-border2);";
      doubanCols.appendChild(colLogin);
      doubanCols.appendChild(colWatch);
      secBodyDouban.appendChild(doubanCols);
      const addDoubanToggle = (label) => {
        const row = document.createElement("div");
        row.style.cssText = "display:flex;justify-content:space-between;align-items:center;padding:8px 6px;cursor:pointer;border-radius:6px;transition:background .12s;";
        row.onmouseenter = () => {
          row.style.background = "var(--fnos-ui-row-hover)";
        };
        row.onmouseleave = () => {
          row.style.background = "transparent";
        };
        const span = document.createElement("span");
        span.textContent = t(label);
        span.style.cssText = "color:var(--fnos-ui-text);font-weight:500;";
        const sw = document.createElement("input");
        sw.type = "checkbox";
        sw.style.cssText = "width:38px;height:21px;cursor:pointer;accent-color:var(--fnos-ui-accent);";
        row.appendChild(span);
        row.appendChild(sw);
        colLogin.appendChild(row);
        return sw;
      };
      const swDouban = addDoubanToggle("\u542F\u7528\u8C46\u74E3\u540C\u6B65");
      swDouban.addEventListener("change", () => {
        ipcRenderer.invoke("settings:set-douban-enabled", swDouban.checked).catch((err) => log("set-douban-enabled failed", err));
      });
      const doubanBtns = document.createElement("div");
      doubanBtns.style.cssText = "display:flex;gap:6px;margin-top:6px;";
      const scanDoubanBtn = mkBtn("\u626B\u7801\u767B\u5F55", true);
      const logoutDoubanBtn = mkBtn("\u9000\u51FA\u767B\u5F55", true);
      const manualBtn = mkBtn("\u4FDD\u5B58 Cookie", true);
      doubanBtns.appendChild(scanDoubanBtn);
      doubanBtns.appendChild(logoutDoubanBtn);
      doubanBtns.appendChild(manualBtn);
      colLogin.appendChild(doubanBtns);
      scanDoubanBtn.addEventListener("click", async (e) => {
        e.stopPropagation();
        doubanStatus.textContent = t("\u8BF7\u5728\u5F39\u51FA\u7684\u7A97\u53E3\u4E2D\u7528\u8C46\u74E3 App \u626B\u7801\u2026");
        doubanStatus.style.color = "var(--fnos-ui-sec)";
        try {
          const r = await ipcRenderer.invoke("douban:open-login");
          if (!r || !r.ok) doubanStatus.textContent = "\u6253\u5F00\u767B\u5F55\u7A97\u53E3\u5931\u8D25\uFF1A" + (r && r.msg || "\u672A\u77E5");
        } catch {
          doubanStatus.textContent = t("\u6253\u5F00\u767B\u5F55\u7A97\u53E3\u5931\u8D25");
        }
      });
      logoutDoubanBtn.addEventListener("click", async (e) => {
        e.stopPropagation();
        await ipcRenderer.invoke("douban:logout");
        refreshDouban();
      });
      const manualWrap = document.createElement("div");
      manualWrap.style.cssText = "margin-top:8px;";
      const manualLabel = document.createElement("div");
      manualLabel.textContent = t("\u624B\u52A8\u7C98\u8D34 Cookie\uFF08\u8C46\u74E3\u98CE\u63A7/\u626B\u7801\u5931\u6548\u65F6\u7528\uFF09");
      manualLabel.style.cssText = "font-size:10.5px;color:var(--fnos-ui-muted);margin-bottom:4px;";
      manualWrap.appendChild(manualLabel);
      const manualTa = document.createElement("input");
      manualTa.type = "text";
      manualTa.placeholder = t("\u7C98\u8D34\u6D4F\u89C8\u5668\u91CC\u8C46\u74E3\u7684 Cookie \u5B57\u7B26\u4E32\uFF08\u542B dbcl2 \u7B49\uFF09");
      manualTa.style.cssText = "width:100%;height:32px;font-size:10.5px;color:var(--fnos-ui-text);background:var(--fnos-ui-input-bg);border:1px solid var(--fnos-ui-border);border-radius:7px;padding:6px 8px;box-sizing:border-box;";
      manualWrap.appendChild(manualTa);
      manualBtn.addEventListener("click", async (e) => {
        e.stopPropagation();
        const r = await ipcRenderer.invoke("douban:manual-cookie", manualTa.value);
        if (r && r.ok) {
          manualTa.value = "";
          refreshDouban();
        } else doubanStatus.textContent = "\u4FDD\u5B58\u5931\u8D25\uFF1A" + (r && r.msg || "\u672A\u77E5");
      });
      colLogin.appendChild(manualWrap);
      const watchedWrap = document.createElement("div");
      watchedWrap.style.cssText = "display:flex;flex-direction:column;gap:8px;";
      const watchedTitle = document.createElement("div");
      watchedTitle.textContent = t("\u5DF2\u89C2\u770B\u5217\u8868 \u2192 \u8C46\u74E3\u300C\u770B\u8FC7\u300D");
      watchedTitle.style.cssText = "font-size:11px;font-weight:600;color:var(--fnos-ui-text);margin-bottom:6px;";
      watchedWrap.appendChild(watchedTitle);
      const watchedStatus = document.createElement("div");
      watchedStatus.style.cssText = "font-size:10.5px;color:var(--fnos-ui-sub);margin-bottom:6px;min-height:14px;line-height:1.5;";
      watchedStatus.textContent = t("\u8BFB\u53D6\u98DE\u725B\u300C\u5DF2\u89C2\u770B\u300D\u5217\u8868\uFF0C\u6279\u91CF\u6807\u8BB0\u5230\u8C46\u74E3\uFF08\u5DF2\u6807\u8BB0\u7684\u4F1A\u8DF3\u8FC7\uFF0C\u4E0D\u91CD\u590D\u6253\uFF09\u3002");
      watchedWrap.appendChild(watchedStatus);
      const syncBtn = mkBtn("\u7ACB\u5373\u540C\u6B65\u5DF2\u89C2\u770B\u5217\u8868", true);
      syncBtn.addEventListener("click", async (e) => {
        e.stopPropagation();
        syncBtn.setAttribute("disabled", "true");
        watchedStatus.textContent = t("\u6B63\u5728\u626B\u63CF\u98DE\u725B\u300C\u5DF2\u89C2\u770B\u300D\u5217\u8868\u2026\uFF08\u9700\u52A0\u8F7D\u5217\u8868\u9875\uFF0C\u7EA6 10 \u79D2\uFF09");
        watchedStatus.style.color = "var(--fnos-ui-sec)";
        const r = await window.fnosScanWatched();
        syncBtn.removeAttribute("disabled");
        if (r && r.error) {
          watchedStatus.textContent = "\u540C\u6B65\u5931\u8D25\uFF1A" + (r.error === "timeout" ? "\u626B\u63CF\u8D85\u65F6" : r.error === "busy" ? "\u4E0A\u4E00\u6B21\u626B\u63CF\u4ECD\u5728\u8FDB\u884C" : r.error);
          watchedStatus.style.color = "var(--fnos-ui-warn)";
        } else if (r) {
          const note = r.note ? "\uFF08" + r.note + "\uFF09" : "";
          watchedStatus.textContent = `\u5B8C\u6210\uFF1A\u5171 ${r.total} \u90E8\uFF0C\u6807\u8BB0\u770B\u8FC7 ${r.marked}\uFF0C\u8DF3\u8FC7 ${r.skipped}\uFF0C\u5931\u8D25 ${r.failed}${note}`;
          watchedStatus.style.color = r.marked > 0 ? "var(--fnos-ui-ok)" : "var(--fnos-ui-sub)";
        }
      });
      watchedWrap.appendChild(syncBtn);
      const autoRow = document.createElement("div");
      autoRow.style.cssText = "display:flex;align-items:center;gap:6px;";
      const autoLabel = document.createElement("span");
      autoLabel.textContent = t("\u81EA\u52A8\u540C\u6B65\u95F4\u9694(\u5206\u949F, 0=\u5173\u95ED):");
      autoLabel.style.cssText = "font-size:10.5px;color:var(--fnos-ui-text);";
      const autoInput = document.createElement("input");
      autoInput.type = "number";
      autoInput.min = "0";
      autoInput.step = "5";
      autoInput.style.cssText = "width:64px;font-size:11px;color:var(--fnos-ui-text);background:var(--fnos-ui-input-bg);border:1px solid var(--fnos-ui-border);border-radius:6px;padding:4px 6px;";
      const autoSave = mkBtn("\u4FDD\u5B58", true);
      autoSave.style.fontSize = "11px";
      autoRow.appendChild(autoLabel);
      autoRow.appendChild(autoInput);
      autoRow.appendChild(autoSave);
      watchedWrap.appendChild(autoRow);
      autoSave.addEventListener("click", async (e) => {
        e.stopPropagation();
        const v = Math.max(0, Math.floor(Number(autoInput.value) || 0));
        const r = await ipcRenderer.invoke("douban:set-watched-scan-interval", v).catch(() => ({ ok: false }));
        if (r && r.ok) {
          watchedStatus.textContent = v > 0 ? `\u5DF2\u8BBE\u7F6E\u6BCF ${v} \u5206\u949F\u81EA\u52A8\u540C\u6B65\u4E00\u6B21\uFF08\u4E0B\u9650 10 \u5206\u949F\uFF09` : "\u5DF2\u5173\u95ED\u81EA\u52A8\u540C\u6B65";
          watchedStatus.style.color = "var(--fnos-ui-ok)";
        }
      });
      ipcRenderer.invoke("douban:get-watched-scan-interval").then((r) => {
        if (r && typeof r.interval === "number") autoInput.value = String(r.interval);
      }).catch(() => {
      });
      colWatch.appendChild(watchedWrap);
      const addSlider = (labelText, min, max, step, value, fmt2, onInput) => {
        const row = document.createElement("div");
        row.style.cssText = "display:flex;flex-direction:column;gap:4px;padding:7px 6px;";
        const head = document.createElement("div");
        head.style.cssText = "display:flex;justify-content:space-between;align-items:center;";
        const span = document.createElement("span");
        span.textContent = labelText;
        span.style.cssText = "color:var(--fnos-ui-text);font-weight:500;font-size:11.5px;";
        const valEl = document.createElement("span");
        valEl.textContent = fmt2(value);
        valEl.style.cssText = "color:var(--fnos-ui-sec);font-size:11px;font-variant-numeric:tabular-nums;";
        head.appendChild(span);
        head.appendChild(valEl);
        const input = document.createElement("input");
        input.type = "range";
        input.min = String(min);
        input.max = String(max);
        input.step = String(step);
        input.value = String(value);
        input.style.cssText = "width:100%;accent-color:var(--fnos-ui-accent);cursor:pointer;";
        input.addEventListener("input", () => {
          const v = parseFloat(input.value);
          valEl.textContent = fmt2(v);
          onInput(v);
        });
        row.appendChild(head);
        row.appendChild(input);
        return { row, input, valEl };
      };
      const addTextarea = (labelText, value, placeholder, onInput) => {
        const row = document.createElement("div");
        row.style.cssText = "display:flex;flex-direction:column;gap:4px;padding:7px 6px;";
        const span = document.createElement("span");
        span.textContent = labelText;
        span.style.cssText = "color:var(--fnos-ui-text);font-weight:500;font-size:11.5px;";
        const ta = document.createElement("textarea");
        ta.value = value;
        ta.placeholder = placeholder;
        ta.rows = 4;
        ta.style.cssText = "width:100%;resize:vertical;border-radius:8px;padding:7px 9px;font-size:11.5px;background:var(--fnos-ui-input-bg)!important;color:var(--fnos-ui-text);border:1px solid var(--fnos-ui-border3);font-family:inherit;line-height:1.5;";
        ta.addEventListener("input", () => onInput(ta.value));
        row.appendChild(span);
        row.appendChild(ta);
        return { row, ta };
      };
      const secTrakt = section("Trakt \u540C\u6B65");
      secTrakt.el.id = "sec-trakt";
      const traBody = secTrakt.body;
      const traHint = document.createElement("div");
      traHint.style.cssText = "font-size:10.5px;color:var(--fnos-ui-sec);padding:0 6px 6px;line-height:1.5;";
      traHint.textContent = t("\u628A\u89C2\u5F71\u8BB0\u5F55\uFF08\u770B\u5B8C\u7684\u7535\u5F71 / \u5DF2\u770B\u7684\u5267\u96C6\u96C6\u6570\uFF09\u540C\u6B65\u5230 trakt.tv \u5386\u53F2\u3002\u9700\u8981\u5728 Trakt \u5E94\u7528\u7BA1\u7406\u9875(trakt.tv/oauth/applications)\u6CE8\u518C\u5E94\u7528\uFF0C\u628A Client ID \u4E0E Secret \u586B\u5230\u8FD9\u91CC\uFF0C\u518D\u70B9\u300C\u8FDE\u63A5 Trakt\u300D\u5B8C\u6210\u8BBE\u5907\u6388\u6743\u3002");
      traBody.appendChild(traHint);
      const maskTra = (t2) => "*".repeat(Math.max(0, t2.length));
      let traRealId = "";
      let traRealSecret = "";
      const mkTraInput = (placeholder) => {
        const inp = document.createElement("input");
        inp.type = "text";
        inp.placeholder = placeholder;
        inp.style.cssText = "width:100%;height:32px;font-size:11px;color:var(--fnos-ui-text);background:var(--fnos-ui-input-bg);border:1px solid var(--fnos-ui-border);border-radius:7px;padding:6px 8px;box-sizing:border-box;margin-bottom:6px;";
        inp.addEventListener("focus", () => {
          if (inp.readOnly) {
            inp.readOnly = false;
            inp.value = "";
          }
        });
        return inp;
      };
      const traIdInput = mkTraInput("Client ID\uFF08Trakt \u5E94\u7528\u8BBE\u7F6E\u9875\u83B7\u53D6\uFF09");
      const traSecretInput = mkTraInput("Client Secret\uFF08\u4E0E ID \u540C\u9875\uFF0C\u52FF\u5916\u4F20\uFF09");
      const traBlurMask = (inp, real) => {
        if (inp.value.trim() === "" && real) {
          inp.value = maskTra(real);
          inp.readOnly = true;
        }
      };
      traIdInput.addEventListener("blur", () => traBlurMask(traIdInput, traRealId));
      traSecretInput.addEventListener("blur", () => traBlurMask(traSecretInput, traRealSecret));
      traBody.appendChild(traIdInput);
      traBody.appendChild(traSecretInput);
      const traBtnRow1 = document.createElement("div");
      traBtnRow1.style.cssText = "display:flex;gap:6px;";
      const traSaveBtn = mkBtn("\u4FDD\u5B58\u51ED\u8BC1", true);
      const traClearBtn = mkBtn("\u6E05\u9664\u51ED\u8BC1", true);
      traBtnRow1.appendChild(traSaveBtn);
      traBtnRow1.appendChild(traClearBtn);
      traBody.appendChild(traBtnRow1);
      const traStatus = document.createElement("div");
      traStatus.style.cssText = "font-size:10.5px;color:var(--fnos-ui-sub);margin-top:6px;min-height:14px;line-height:1.5;";
      traBody.appendChild(traStatus);
      const traRefreshStatus = async () => {
        const st = await ipcRenderer.invoke("trakt:get-status").catch(() => null);
        if (st && st.connected) {
          const exp = st.expiresAt ? "\uFF0C\u6709\u6548\u671F\u81F3 " + new Date(st.expiresAt).toLocaleDateString() : "";
          traStatus.textContent = "\u5DF2\u8FDE\u63A5 Trakt" + exp;
          traStatus.style.color = "var(--fnos-ui-ok)";
        } else if (st && st.configured) {
          traStatus.textContent = t("\u51ED\u8BC1\u5DF2\u4FDD\u5B58\uFF0C\u5C1A\u672A\u8FDE\u63A5\u3002");
          traStatus.style.color = "var(--fnos-ui-sub)";
        } else {
          traStatus.textContent = t("\u672A\u914D\u7F6E\u3002");
          traStatus.style.color = "var(--fnos-ui-sub)";
        }
      };
      traSaveBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        const id = traIdInput.value.trim();
        const sec = traSecretInput.value.trim();
        if (!id || !sec) {
          traStatus.textContent = t("Client ID \u4E0E Secret \u5747\u5FC5\u586B\uFF08\u6E05\u9664\u8BF7\u7528\u300C\u6E05\u9664\u51ED\u8BC1\u300D\uFF09\u3002");
          traStatus.style.color = "var(--fnos-ui-warn)";
          return;
        }
        ipcRenderer.invoke("trakt:save-credentials", id, sec).then((r) => {
          if (r && r.error) throw new Error(r.error);
          traRealId = id;
          traRealSecret = sec;
          traIdInput.value = maskTra(id);
          traIdInput.readOnly = true;
          traSecretInput.value = maskTra(sec);
          traSecretInput.readOnly = true;
          void traRefreshStatus();
        }).catch((err) => {
          traStatus.textContent = "\u4FDD\u5B58\u5931\u8D25: " + (err && err.message ? err.message : err);
          traStatus.style.color = "var(--fnos-ui-warn)";
        });
      });
      traClearBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        ipcRenderer.invoke("trakt:clear-credentials").then(() => {
          traRealId = "";
          traRealSecret = "";
          traIdInput.value = "";
          traIdInput.readOnly = false;
          traSecretInput.value = "";
          traSecretInput.readOnly = false;
          void traRefreshStatus();
        }).catch(() => {
        });
      });
      const traBtnRow2 = document.createElement("div");
      traBtnRow2.style.cssText = "display:flex;gap:6px;margin-top:8px;";
      const traConnectBtn = mkBtn("\u8FDE\u63A5 Trakt", true);
      const traSyncBtn = mkBtn("\u7ACB\u5373\u540C\u6B65\u89C2\u5F71\u8BB0\u5F55", true);
      const traDiscBtn = mkBtn("\u65AD\u5F00\u8FDE\u63A5", true);
      traBtnRow2.appendChild(traConnectBtn);
      traBtnRow2.appendChild(traSyncBtn);
      traBtnRow2.appendChild(traDiscBtn);
      traBody.appendChild(traBtnRow2);
      const traCodeBox = document.createElement("div");
      traCodeBox.style.cssText = "display:none;margin-top:8px;padding:8px 10px;border-radius:8px;background:var(--fnos-ui-input-bg);border:1px solid var(--fnos-ui-border);font-size:11px;line-height:1.7;";
      traBody.appendChild(traCodeBox);
      const traSyncResult = document.createElement("div");
      traSyncResult.style.cssText = "font-size:10.5px;color:var(--fnos-ui-sub);margin-top:6px;min-height:14px;line-height:1.5;";
      traBody.appendChild(traSyncResult);
      const traScrobRow = document.createElement("div");
      traScrobRow.style.cssText = "display:flex;justify-content:space-between;align-items:center;gap:10px;padding:10px 2px 0;margin-top:8px;";
      const traScrobLabelWrap = document.createElement("div");
      traScrobLabelWrap.style.cssText = "min-width:0;";
      const traScrobLabel = document.createElement("div");
      traScrobLabel.style.cssText = "font-size:12.5px;font-weight:600;color:var(--fnos-ui-text);";
      traScrobLabel.textContent = t("\u5B9E\u65F6\u540C\u6B65\u64AD\u653E\uFF08scrobble\uFF09");
      const traScrobSub = document.createElement("div");
      traScrobSub.style.cssText = "font-size:10.5px;color:var(--fnos-ui-muted2,#5a6480);line-height:1.5;margin-top:2px;";
      traScrobSub.textContent = t("\u64AD\u653E\u65F6\u5B9E\u65F6\u6253\u70B9\u5230 Trakt\uFF08\u5F00\u59CB/\u6682\u505C/\u770B\u5B8C\u226580% \u81EA\u52A8\u8BB0\u5F55\uFF09\uFF0C\u9700\u5148\u8FDE\u63A5 Trakt\u3002");
      traScrobLabelWrap.appendChild(traScrobLabel);
      traScrobLabelWrap.appendChild(traScrobSub);
      const traScrobBtn = mkBtn("\u2026", true);
      traScrobRow.appendChild(traScrobLabelWrap);
      traScrobRow.appendChild(traScrobBtn);
      traBody.appendChild(traScrobRow);
      const paintScrob = (on) => {
        traScrobBtn.textContent = on ? "\u5DF2\u5F00\u542F \u2713" : "\u5DF2\u5173\u95ED";
        traScrobBtn.style.background = on ? "var(--fnos-ui-exit-on)" : "var(--fnos-ui-btn-bg2)";
        traScrobBtn.style.color = on ? "#fff" : "var(--fnos-ui-btn-text)";
      };
      ipcRenderer.invoke("trakt:get-scrobble-enabled").then((r) => {
        paintScrob(!!(r && r.enabled));
      }).catch(() => {
      });
      traScrobBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        const cur = traScrobBtn.textContent || "";
        const next = cur.indexOf("\u5DF2\u5F00\u542F") === -1;
        ipcRenderer.invoke("trakt:set-scrobble-enabled", next).then((r) => {
          paintScrob(!!(r && r.enabled));
        }).catch(() => {
        });
      });
      traConnectBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        traStatus.textContent = t("\u6B63\u5728\u83B7\u53D6\u8BBE\u5907\u7801\u2026");
        traStatus.style.color = "var(--fnos-ui-sub)";
        ipcRenderer.invoke("trakt:device-start").then((r) => {
          if (r && r.error) {
            traStatus.textContent = r.error;
            traStatus.style.color = "var(--fnos-ui-warn)";
            return;
          }
          const url = String(r.verification_url || "https://trakt.tv/activate");
          const code = String(r.user_code || "");
          traCodeBox.style.display = "block";
          traCodeBox.innerHTML = "";
          const l1 = document.createElement("div");
          l1.textContent = t("1. \u6253\u5F00\u6388\u6743\u9875\uFF1A");
          const link = document.createElement("a");
          link.href = url;
          link.textContent = url;
          link.style.color = "var(--fnos-ui-accent)";
          link.addEventListener("click", (ev) => {
            ev.preventDefault();
            try {
              (init_electron(), __toCommonJS(electron_exports)).shell.openExternal(url);
            } catch {
            }
          });
          l1.appendChild(link);
          const l2 = document.createElement("div");
          l2.textContent = t("2. \u8F93\u5165\u6388\u6743\u7801\uFF1A");
          const codeEl = document.createElement("span");
          codeEl.textContent = code;
          codeEl.style.cssText = "font-size:15px;font-weight:700;letter-spacing:2px;color:var(--fnos-ui-text);user-select:all;cursor:pointer;margin-left:4px;";
          codeEl.title = "\u70B9\u51FB\u590D\u5236";
          codeEl.addEventListener("click", () => {
            try {
              navigator.clipboard.writeText(code);
              codeEl.title = "\u5DF2\u590D\u5236";
            } catch {
            }
          });
          l2.appendChild(codeEl);
          const l3 = document.createElement("div");
          l3.textContent = t("3. \u6388\u6743\u540E\u672C\u7A97\u53E3\u81EA\u52A8\u5B8C\u6210\u8FDE\u63A5\uFF08\u7B49\u5F85\u4E2D\u2026\uFF09");
          traCodeBox.appendChild(l1);
          traCodeBox.appendChild(l2);
          traCodeBox.appendChild(l3);
          traStatus.textContent = t("\u7B49\u5F85\u6388\u6743\u4E2D\u2026");
        }).catch((err) => {
          traStatus.textContent = "\u5931\u8D25: " + (err && err.message ? err.message : err);
          traStatus.style.color = "var(--fnos-ui-warn)";
        });
      });
      ipcRenderer.on("trakt:connected", () => {
        traCodeBox.style.display = "none";
        traStatus.textContent = t("\u5DF2\u8FDE\u63A5 Trakt \u2713");
        traStatus.style.color = "var(--fnos-ui-ok)";
        void traRefreshStatus();
      });
      ipcRenderer.on("trakt:device-error", (_e, msg) => {
        traCodeBox.style.display = "none";
        traStatus.textContent = String(msg || "\u6388\u6743\u5931\u8D25");
        traStatus.style.color = "var(--fnos-ui-warn)";
      });
      traDiscBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        ipcRenderer.invoke("trakt:device-cancel").catch(() => {
        });
        ipcRenderer.invoke("trakt:disconnect").then(() => void traRefreshStatus()).catch(() => {
        });
      });
      traSyncBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        traSyncResult.textContent = t("\u540C\u6B65\u4E2D\u2026\uFF08\u626B\u63CF\u5A92\u4F53\u5E93\u5E76\u5199\u5165 Trakt\uFF0C\u53EF\u80FD\u9700\u8981\u4E00\u70B9\u65F6\u95F4\uFF09");
        ipcRenderer.invoke("trakt:sync-watched").then((r) => {
          if (r && r.error) {
            traSyncResult.textContent = "\u540C\u6B65\u5931\u8D25: " + (r.error === "busy" ? "\u4E0A\u4E00\u6B21\u540C\u6B65\u4ECD\u5728\u8FDB\u884C" : r.error);
            traSyncResult.style.color = "var(--fnos-ui-warn)";
            return;
          }
          traSyncResult.textContent = "\u540C\u6B65\u5B8C\u6210\uFF1A\u65B0\u589E\u7535\u5F71 " + (r.addedMovies || 0) + " \u90E8 / \u5267\u96C6\u96C6\u6570 " + (r.addedEpisodes || 0) + " \u6761\uFF0C\u672A\u8BC6\u522B " + (r.notFound || 0) + (r.noIdMovies || r.noIdShows ? "\uFF08\u6807\u9898\u641C\u7D22\u672A\u547D\u4E2D " + (r.noIdMovies || 0) + " \u90E8\u7535\u5F71 / " + (r.noIdShows || 0) + " \u90E8\u5267\uFF09" : "");
          traSyncResult.style.color = "var(--fnos-ui-ok)";
        }).catch((err) => {
          traSyncResult.textContent = "\u540C\u6B65\u5931\u8D25: " + (err && err.message ? err.message : err);
          traSyncResult.style.color = "var(--fnos-ui-warn)";
        });
      });
      ipcRenderer.invoke("trakt:get-credentials").then((r) => {
        if (r && r.configured) {
          traRealId = r.clientId || "";
          traRealSecret = r.clientSecret || "";
          traIdInput.value = maskTra(traRealId);
          traIdInput.readOnly = true;
          traSecretInput.value = maskTra(traRealSecret);
          traSecretInput.readOnly = true;
        }
        void traRefreshStatus();
      }).catch(() => {
      });
      const secDanmaku = section("\u5F39\u5E55\u5C4F\u853D\u4E0E\u6837\u5F0F");
      secDanmaku.el.id = "sec-danmaku";
      const danBody = secDanmaku.body;
      let _danTimer = null;
      const danHint = document.createElement("div");
      danHint.style.cssText = "font-size:10.5px;color:var(--fnos-ui-sec);padding:2px 6px 4px;line-height:1.5;";
      danHint.textContent = t("\u300C\u5F39\u5E55\u6837\u5F0F\u300D\uFF08\u900F\u660E\u5EA6/\u5B57\u53F7/\u63CF\u8FB9\u7B49\uFF09\u8BF7\u5728\u64AD\u653E\u65F6\u901A\u8FC7 MPV \u5E95\u90E8\u63A7\u5236\u680F\u8C03\u6574\uFF1B\u672C\u5361\u7BA1\u7406 B\u7AD9 \u5F39\u5E55\u7684\u5C4F\u853D\u3002");
      danBody.appendChild(danHint);
      const danFold = mkFold("\u5C4F\u853D\u7C7B\u578B\u3001\u5C4F\u853D\u8BCD\u3001\u5F39\u5E55\u6587\u4EF6\u5939");
      danBody.appendChild(danFold.fold);
      const danFoldBody = danFold.body;
      overlay._expandDanmakuFold = () => danFold.setOpen(true);
      const BLOCK_TYPES = [
        { key: "top", label: "\u9876\u90E8\u5F39\u5E55" },
        { key: "bottom", label: "\u5E95\u90E8\u5F39\u5E55" },
        { key: "scroll", label: "\u6EDA\u52A8\u5F39\u5E55" },
        { key: "reverse", label: "\u9006\u5411\u5F39\u5E55" },
        { key: "advanced", label: "\u9AD8\u7EA7\u5F39\u5E55" },
        { key: "color", label: "\u5F69\u8272\u5F39\u5E55" }
      ];
      const blockToggles = [];
      let danBlacklist;
      function pushDan() {
        const blockTypes = blockToggles.filter((b) => b.input.checked).map((b) => b.key);
        const blacklist = danBlacklist ? danBlacklist.ta.value : "";
        const payload = { blockTypes, blacklist };
        if (_danTimer) clearTimeout(_danTimer);
        _danTimer = setTimeout(() => {
          ipcRenderer.invoke("settings:set-bili-danmaku-style", payload).catch((err) => log("set-bili-danmaku-style failed", err));
        }, 300);
      }
      for (const bt of BLOCK_TYPES) {
        const t2 = addToggle(bt.label);
        t2.checked = false;
        t2.addEventListener("change", pushDan);
        danFoldBody.appendChild(t2.parentElement);
        blockToggles.push({ key: bt.key, input: t2 });
      }
      danBlacklist = addTextarea("\u5C4F\u853D\u8BCD\uFF08\u6BCF\u884C\u4E00\u6761\uFF0C\u652F\u6301\u6B63\u5219\uFF09", "", "\u4F8B\u5982\uFF1A\n\u5E7F\u544A\n\u5173\u6CE8.*", pushDan);
      danFoldBody.appendChild(danBlacklist.row);
      const danFoldNote = document.createElement("div");
      danFoldNote.style.cssText = "font-size:10.5px;color:var(--fnos-ui-sec);padding:4px 6px 0;line-height:1.5;";
      danFoldNote.textContent = t("\u5C4F\u853D\u7C7B\u578B\u4E0E\u5C4F\u853D\u8BCD\u4E8E\u4E0B\u4E00\u6B21 B\u7AD9 \u5F39\u5E55\u52A0\u8F7D\u65F6\u751F\u6548\u3002");
      danFoldBody.appendChild(danFoldNote);
      const secDandan = section("\u5F39\u5F39play");
      const ddBody = secDandan.body;
      const ddStateLine = document.createElement("div");
      ddStateLine.style.cssText = "font-size:11.5px;color:var(--fnos-ui-warn);line-height:1.5;";
      ddBody.appendChild(ddStateLine);
      const ddFold = mkFold("\u5F00\u653E API \u51ED\u8BC1\uFF08AppId / Secret\uFF09");
      ddBody.appendChild(ddFold.fold);
      const ddFoldBody = ddFold.body;
      const ddHint = document.createElement("div");
      ddHint.style.cssText = "font-size:10.5px;color:var(--fnos-ui-sec);padding:0 6px 6px;line-height:1.5;";
      ddHint.textContent = t("\u5185\u7F6E\u5171\u4EAB\u51ED\u8BC1\u5DF2\u88AB\u5F39\u5F39play\u5B98\u65B9\u63A5\u53E3\u5C01\u7981\uFF08\u5F39\u5E55\u6052\u300C\u65E0\u6570\u636E\u300D\uFF09\u3002\u5728\u5F39\u5F39play\u5F00\u653E\u5E73\u53F0\u6CE8\u518C\u5E94\u7528\u540E\uFF0C\u586B\u5165\u4E13\u5C5E AppId \u4E0E Secret \u5373\u53EF\u6062\u590D\uFF1B\u4E24\u9879\u90FD\u586B\u624D\u751F\u6548\uFF0C\u6E05\u9664\u540E\u56DE\u843D\u5185\u7F6E\u51ED\u8BC1\u3002\u4E0B\u6B21 MPV \u64AD\u653E\u65F6\u751F\u6548\u3002");
      ddFoldBody.appendChild(ddHint);
      const maskDd = (t2) => "*".repeat(Math.max(0, t2.length));
      let ddRealId = "";
      let ddRealSecret = "";
      const mkDdInput = (placeholder) => {
        const inp = document.createElement("input");
        inp.type = "text";
        inp.placeholder = placeholder;
        inp.style.cssText = "width:100%;height:32px;font-size:11px;color:var(--fnos-ui-text);background:var(--fnos-ui-input-bg);border:1px solid var(--fnos-ui-border);border-radius:7px;padding:6px 8px;box-sizing:border-box;margin-bottom:6px;";
        inp.addEventListener("focus", () => {
          if (inp.readOnly) {
            inp.readOnly = false;
            inp.value = "";
          }
        });
        return inp;
      };
      const ddIdInput = mkDdInput("\u5F39\u5F39play AppId\uFF08\u5982 gz2wnihj9d \u5F62\u5F0F\u7684\u4E13\u5C5E id\uFF09");
      const ddSecretInput = mkDdInput("\u5F39\u5F39play Secret\uFF08\u6CE8\u518C\u5E94\u7528\u540E\u83B7\u5F97\uFF0C\u52FF\u5916\u4F20\uFF09");
      const ddBlurMask = (inp, real) => {
        if (inp.value.trim() === "" && real) {
          inp.value = maskDd(real);
          inp.readOnly = true;
        }
      };
      ddIdInput.addEventListener("blur", () => ddBlurMask(ddIdInput, ddRealId));
      ddSecretInput.addEventListener("blur", () => ddBlurMask(ddSecretInput, ddRealSecret));
      ddFoldBody.appendChild(ddIdInput);
      ddFoldBody.appendChild(ddSecretInput);
      const ddBtns = document.createElement("div");
      ddBtns.style.cssText = "display:flex;gap:6px;";
      const ddSaveBtn = mkBtn("\u4FDD\u5B58\u51ED\u8BC1", true);
      const ddClearBtn = mkBtn("\u6E05\u9664\u51ED\u8BC1", true);
      ddBtns.appendChild(ddSaveBtn);
      ddBtns.appendChild(ddClearBtn);
      ddFoldBody.appendChild(ddBtns);
      const ddStatus = document.createElement("div");
      ddStatus.style.cssText = "font-size:10.5px;color:var(--fnos-ui-sub);margin-top:6px;min-height:14px;";
      ddFoldBody.appendChild(ddStatus);
      const ddSetState = (configured) => {
        ddStateLine.textContent = configured ? t("\u5DF2\u914D\u7F6E\u81EA\u5B9A\u4E49\u51ED\u8BC1") : t("\u672A\u914D\u7F6E\uFF08\u5185\u7F6E\u5171\u4EAB\u51ED\u8BC1\u5DF2\u88AB\u5F39\u5F39play \u5C01\u7981\uFF0C\u5F39\u5E55\u6052\u300C\u65E0\u6570\u636E\u300D\uFF09");
        ddStateLine.style.color = configured ? "var(--fnos-ui-sub)" : "var(--fnos-ui-warn)";
      };
      ddSaveBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        const id = ddIdInput.value.trim();
        const secret = ddSecretInput.value.trim();
        if (!id || !secret) {
          ddStatus.textContent = t("AppId \u4E0E Secret \u4E24\u9879\u90FD\u5FC5\u586B\uFF08\u6E05\u9664\u8BF7\u7528\u300C\u6E05\u9664\u51ED\u8BC1\u300D\uFF09\u3002");
          ddStatus.style.color = "var(--fnos-ui-warn)";
          return;
        }
        ipcRenderer.invoke("settings:set-dandanplay-credentials", { appId: id, appSecret: secret }).then(() => {
          ddRealId = id;
          ddRealSecret = secret;
          ddIdInput.value = maskDd(id);
          ddIdInput.readOnly = true;
          ddSecretInput.value = maskDd(secret);
          ddSecretInput.readOnly = true;
          ddStatus.textContent = t("\u5DF2\u4FDD\u5B58\uFF0C\u4E0B\u6B21 MPV \u64AD\u653E\u65F6\u751F\u6548\u3002");
          ddStatus.style.color = "var(--fnos-ui-sub)";
          ddSetState(true);
        }).catch((err) => {
          ddStatus.textContent = "\u4FDD\u5B58\u5931\u8D25: " + (err && err.message ? err.message : err);
          ddStatus.style.color = "var(--fnos-ui-warn)";
        });
      });
      ddClearBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        ipcRenderer.invoke("settings:set-dandanplay-credentials", { appId: "", appSecret: "" }).then(() => {
          ddRealId = "";
          ddRealSecret = "";
          ddIdInput.value = "";
          ddIdInput.readOnly = false;
          ddSecretInput.value = "";
          ddSecretInput.readOnly = false;
          ddStatus.textContent = t("\u5DF2\u6E05\u9664\uFF0C\u56DE\u843D\u811A\u672C\u5185\u7F6E\u5171\u4EAB\u51ED\u8BC1\uFF0C\u4E0B\u6B21 MPV \u64AD\u653E\u65F6\u751F\u6548\u3002");
          ddSetState(false);
        }).catch((err) => {
          ddStatus.textContent = "\u6E05\u9664\u5931\u8D25: " + (err && err.message ? err.message : err);
          ddStatus.style.color = "var(--fnos-ui-warn)";
        });
      });
      const secDmApi = section("\u81EA\u5EFA\u5F39\u5E55\u63A5\u53E3\uFF08danmu_api\uFF09");
      const dmApiBody = secDmApi.body;
      const dmApiRow = document.createElement("div");
      dmApiRow.style.cssText = "display:flex;justify-content:space-between;align-items:center;padding:8px 6px;cursor:pointer;border-radius:6px;transition:background .12s;";
      dmApiRow.onmouseenter = () => {
        dmApiRow.style.background = "var(--fnos-ui-row-hover)";
      };
      dmApiRow.onmouseleave = () => {
        dmApiRow.style.background = "transparent";
      };
      const dmApiTextLabel = document.createElement("span");
      dmApiTextLabel.textContent = t("\u542F\u7528\u81EA\u5EFA\u5F39\u5E55\u63A5\u53E3\uFF08\u4F18\u5148\u4E8E B\u7AD9\u5F39\u5E55\uFF09");
      dmApiTextLabel.style.cssText = "color:var(--fnos-ui-text);font-weight:500;";
      const swDanmuApi = document.createElement("input");
      swDanmuApi.type = "checkbox";
      swDanmuApi.style.cssText = "width:38px;height:21px;cursor:pointer;accent-color:var(--fnos-ui-accent);";
      dmApiRow.appendChild(dmApiTextLabel);
      dmApiRow.appendChild(swDanmuApi);
      dmApiBody.appendChild(dmApiRow);
      dmApiRow.addEventListener("click", (e) => {
        if (e.target !== swDanmuApi) swDanmuApi.click();
      });
      const dmApiStatus = document.createElement("div");
      dmApiStatus.style.cssText = "font-size:10.5px;color:var(--fnos-ui-sub);padding:0 6px 4px;line-height:1.5;min-height:14px;";
      dmApiBody.appendChild(dmApiStatus);
      const dmApiFold = mkFold("\u670D\u52A1\u5730\u5740\u4E0E\u8FDE\u901A\u6D4B\u8BD5");
      dmApiBody.appendChild(dmApiFold.fold);
      const dmApiFoldBody = dmApiFold.body;
      const dmApiHint = document.createElement("div");
      dmApiHint.style.cssText = "font-size:10.5px;color:var(--fnos-ui-sec);padding:0 6px 6px;line-height:1.5;";
      dmApiHint.textContent = t("\u586B\u5165 NAS \u4E0A\u90E8\u7F72\u7684 danmu_api \u670D\u52A1\u5730\u5740\uFF08\u805A\u5408\u54D4\u54E9/\u7231\u5947\u827A/\u4F18\u9177/\u817E\u8BAF\u7B49\u591A\u5E73\u53F0\u5F39\u5E55\uFF0C\u5BC6\u5EA6\u901A\u5E38\u9AD8\u4E8E\u5355\u6E90 B\u7AD9\uFF09\u3002\u5F00\u542F\u540E\u4F5C\u4E3A\u5F39\u5E55\u4F18\u9009\u6E90\uFF0C\u672A\u547D\u4E2D\u6216\u672A\u542F\u7528\u65F6\u81EA\u52A8\u964D\u7EA7\u5230\u5185\u7F6E B\u7AD9 \u5F39\u5E55\u83B7\u53D6\u3002\u4E0B\u6B21 MPV \u64AD\u653E\u65F6\u751F\u6548\u3002");
      dmApiFoldBody.appendChild(dmApiHint);
      const dmApiInput = document.createElement("input");
      dmApiInput.type = "text";
      dmApiInput.placeholder = "http://192.168.1.10:9321";
      dmApiInput.style.cssText = "width:100%;height:32px;font-size:11px;color:var(--fnos-ui-text);background:var(--fnos-ui-input-bg);border:1px solid var(--fnos-ui-border);border-radius:7px;padding:6px 8px;box-sizing:border-box;margin:2px 0 6px;";
      dmApiFoldBody.appendChild(dmApiInput);
      const dmApiBtns = document.createElement("div");
      dmApiBtns.style.cssText = "display:flex;gap:6px;";
      const dmApiSaveBtn = mkBtn("\u4FDD\u5B58", true);
      const dmApiTestBtn = mkBtn("\u6D4B\u8BD5\u8FDE\u63A5", true);
      dmApiBtns.appendChild(dmApiSaveBtn);
      dmApiBtns.appendChild(dmApiTestBtn);
      dmApiFoldBody.appendChild(dmApiBtns);
      const dmApiSave = () => {
        const base2 = dmApiInput.value.trim().replace(/\/+$/, "");
        ipcRenderer.invoke("settings:set-danmu-api", { enabled: swDanmuApi.checked, base: base2 }).then((r) => {
          if (r && r.ok === false) {
            dmApiStatus.textContent = String(r.error || t("\u4FDD\u5B58\u5931\u8D25"));
            dmApiStatus.style.color = "var(--fnos-ui-warn)";
            return;
          }
          dmApiStatus.textContent = swDanmuApi.checked ? t("\u5DF2\u4FDD\u5B58\u5E76\u542F\u7528\uFF0C\u4E0B\u6B21 MPV \u64AD\u653E\u65F6\u751F\u6548\u3002") : t("\u5DF2\u4FDD\u5B58\u5E76\u5173\u95ED\uFF0C\u56DE\u843D\u5185\u7F6E B\u7AD9 \u5F39\u5E55\u83B7\u53D6\u3002");
          dmApiStatus.style.color = "var(--fnos-ui-sub)";
        }).catch((err) => {
          dmApiStatus.textContent = t("\u4FDD\u5B58\u5931\u8D25") + ": " + (err && err.message ? err.message : err);
          dmApiStatus.style.color = "var(--fnos-ui-warn)";
        });
      };
      swDanmuApi.addEventListener("change", () => {
        if (swDanmuApi.checked && !dmApiInput.value.trim()) dmApiFold.setOpen(true);
        dmApiSave();
      });
      dmApiSaveBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        dmApiSave();
      });
      dmApiTestBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        dmApiStatus.textContent = t("\u6B63\u5728\u6D4B\u8BD5\u8FDE\u63A5\u2026");
        dmApiStatus.style.color = "var(--fnos-ui-sub)";
        ipcRenderer.invoke("settings:test-danmu-api", dmApiInput.value.trim()).then((r) => {
          dmApiStatus.textContent = String(r && r.message || (r && r.ok ? t("\u8FDE\u63A5\u6B63\u5E38") : t("\u8FDE\u63A5\u5931\u8D25")));
          dmApiStatus.style.color = r && r.ok ? "var(--fnos-ui-sub)" : "var(--fnos-ui-warn)";
        }).catch((err) => {
          dmApiStatus.textContent = t("\u8FDE\u63A5\u5931\u8D25") + ": " + (err && err.message ? err.message : err);
          dmApiStatus.style.color = "var(--fnos-ui-warn)";
        });
      });
      const biliFolderBtn = mkBtn("\u6253\u5F00\u5F39\u5E55\u6587\u4EF6\u5939", true);
      biliFolderBtn.style.marginTop = "10px";
      danFoldBody.appendChild(biliFolderBtn);
      biliFolderBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        ipcRenderer.invoke("bili:open-danmaku-folder").catch((err) => log("bili:open-danmaku-folder failed", err));
      });
      const secInterp = section("\u63D2\u5E27\uFF08AI \u8865\u5E27\uFF09");
      const interpBody = secInterp.body;
      const interpEnabledToggle = addToggle("\u9ED8\u8BA4\u5F00\u542F\u63D2\u5E27\uFF08\u542F\u52A8\u5373\u751F\u6548\uFF09");
      interpBody.appendChild(interpEnabledToggle.parentElement);
      const engineLabel = document.createElement("div");
      engineLabel.textContent = t("\u63D2\u5E27\u5F15\u64CE");
      engineLabel.style.cssText = "color:var(--fnos-ui-muted);font-size:11.5px;margin:10px 0 5px;";
      interpBody.appendChild(engineLabel);
      const engineSel = document.createElement("select");
      engineSel.id = "fntv-interp-engine";
      engineSel.style.cssText = "width:100%;font-size:12px;color:var(--fnos-ui-text);background:var(--fnos-ui-input-bg);border:1px solid var(--fnos-ui-border);border-radius:7px;padding:6px 8px;cursor:pointer;";
      [
        ["auto", "\u81EA\u52A8\uFF08SVP \u2192 RIFE \u2192 \u5185\u7F6E\u5E73\u6ED1\u8FD0\u52A8\uFF09"],
        ["builtin", "MPV \u5185\u7F6E\u5E73\u6ED1\u8FD0\u52A8\uFF08\u65E0\u9700\u989D\u5916\u5F15\u64CE\uFF09"],
        ["svp", "SVP\uFF08\u9700\u672C\u673A\u5B89\u88C5\u5E76\u8FD0\u884C SmoothVideo Project\uFF09"],
        ["rife", "RIFE AI \u8865\u5E27\uFF08\u9700 rife-ncnn-vulkan \u7B49\u8FD0\u884C\u65F6\uFF09"],
        ["nvidia", "N \u5361 Smooth Motion\uFF08RTX50 \u9A71\u52A8\u7EA7\uFF0C\u9700\u5728 NVIDIA App \u5F00\u542F\uFF09"]
      ].forEach(([k, label]) => {
        const o = document.createElement("option");
        o.value = k;
        o.textContent = label;
        engineSel.appendChild(o);
      });
      interpBody.appendChild(engineSel);
      const pathLabel = document.createElement("div");
      pathLabel.textContent = t("\u5F15\u64CE\u8DEF\u5F84\uFF08SVP \u76EE\u5F55 / RIFE \u53EF\u6267\u884C\u6587\u4EF6\uFF0C\u7559\u7A7A=\u81EA\u52A8\u63A2\u6D4B\uFF09");
      pathLabel.style.cssText = "color:var(--fnos-ui-muted);font-size:11.5px;margin:10px 0 5px;";
      interpBody.appendChild(pathLabel);
      const pathInput = document.createElement("input");
      pathInput.type = "text";
      pathInput.placeholder = "\u4F8B\u5982\uFF1AC:\\Program Files (x86)\\SVP 4";
      pathInput.style.cssText = "width:100%;font-size:12px;color:var(--fnos-ui-text);background:var(--fnos-ui-input-bg);border:1px solid var(--fnos-ui-border);border-radius:7px;padding:6px 8px;";
      interpBody.appendChild(pathInput);
      const interpHint = document.createElement("div");
      interpHint.style.cssText = "font-size:10.5px;color:var(--fnos-ui-sec);padding:8px 0 0;line-height:1.5;";
      interpHint.textContent = t("\u64AD\u653E\u65F6\u53EF\u5728 MPV \u5E95\u90E8\u63A7\u5236\u680F\u70B9\u300C\u63D2\u5E27\u300D\u6309\u94AE\u5B9E\u65F6\u5F00\u5173\u3002\u9009 SVP/RIFE \u9700\u672C\u673A\u5DF2\u5B89\u88C5\u5BF9\u5E94\u5F15\u64CE\u5E76\u914D\u597D\uFF0C\u672A\u5B89\u88C5\u65F6\u81EA\u52A8\u56DE\u9000 MPV \u5185\u7F6E\u5E73\u6ED1\u8FD0\u52A8\uFF1B\u9009 N \u5361\u9700 RTX50+ \u5E76\u5728 NVIDIA App \u5F00\u542F\u300CSmooth Motion\uFF08\u89C6\u9891\uFF09\u300D\u3002");
      interpBody.appendChild(interpHint);
      const secRender = section("\u6E32\u67D3\u753B\u8D28");
      const renderBody = secRender.body;
      const renderLabel = document.createElement("div");
      renderLabel.textContent = t("\u6E32\u67D3\u9884\u8BBE");
      renderLabel.style.cssText = "color:var(--fnos-ui-muted);font-size:11.5px;margin:4px 0 6px;";
      renderBody.appendChild(renderLabel);
      const renderSeg = document.createElement("div");
      renderSeg.style.cssText = "display:flex;gap:6px;margin-bottom:10px;";
      const renderBtns = {};
      const RENDER_PRESETS = [
        ["perf", "\u6027\u80FD\u4F18\u5148", "\u4F4E\u914D\u673A/\u6838\u663E \u6D41\u7545\u4F18\u5148\uFF08\u53CC\u7EBF\u6027\u7F29\u653E\uFF0C\u5173\u95ED\u53BB\u566A\u5E26\uFF09"],
        ["balanced", "\u5747\u8861", "\u9ED8\u8BA4\u63A8\u8350\uFF08spline36 \u7F29\u653E + \u53BB\u566A\u5E26\uFF09"],
        ["quality", "\u9AD8\u753B\u8D28", "gpu-next + EWA Lanczos \u9510\u5229\u7F29\u653E + \u5CF0\u503C\u68C0\u6D4B HDR \u6620\u5C04"]
      ];
      const paintRender = (cur) => {
        for (const k of Object.keys(renderBtns)) {
          const on = k === cur;
          renderBtns[k].style.background = on ? "var(--fnos-ui-exit-on)" : "var(--fnos-ui-btn-bg2)";
          renderBtns[k].style.color = on ? "#fff" : "var(--fnos-ui-btn-text)";
          renderBtns[k].style.borderColor = on ? "transparent" : "var(--fnos-ui-border)";
        }
      };
      for (const [k, label] of RENDER_PRESETS.map(([k2, l]) => [k2, l])) {
        const b = document.createElement("button");
        b.style.cssText = "flex:1;padding:8px 0;border:1px solid var(--fnos-ui-border);border-radius:9px;cursor:pointer;font-size:12px;font-weight:600;font-family:inherit;transition:all .15s ease;";
        b.textContent = label;
        renderBtns[k] = b;
        renderSeg.appendChild(b);
      }
      renderBody.appendChild(renderSeg);
      const renderDesc = document.createElement("div");
      renderDesc.style.cssText = "font-size:10.5px;color:var(--fnos-ui-sec);padding:6px 0 0;line-height:1.5;min-height:30px;";
      renderBody.appendChild(renderDesc);
      const renderHint = document.createElement("div");
      renderHint.style.cssText = "font-size:10.5px;color:var(--fnos-ui-sub);padding:6px 0 0;line-height:1.5;";
      renderHint.textContent = t("\u6E32\u67D3\u7BA1\u7EBF(vo)\u53D8\u66F4\u9700\u91CD\u542F\u5E94\u7528\u540E\u751F\u6548\uFF1B\u753B\u8D28\u6863\u4F4D\u4EA6\u53EF\u88AB\u300C\u7740\u8272\u5668/ICC\u300D\u8BBE\u7F6E\u53E0\u52A0\u3002");
      renderBody.appendChild(renderHint);
      const DESCS = {};
      for (const [k, , desc] of RENDER_PRESETS) DESCS[k] = desc;
      const applyRender = (preset) => {
        paintRender(preset);
        renderDesc.textContent = DESCS[preset] || "";
        ipcRenderer.invoke("mpv:set-render-preset", { preset }).then((r) => {
          if (r && r.ok) renderDesc.textContent = (DESCS[preset] || "") + "\uFF08\u5DF2\u4FDD\u5B58\uFF0C\u91CD\u542F\u5E94\u7528\u540E\u5BF9\u6E32\u67D3\u7BA1\u7EBF\u751F\u6548\uFF09";
        }).catch(() => {
        });
      };
      for (const k of Object.keys(renderBtns)) {
        renderBtns[k].addEventListener("click", (e) => {
          e.stopPropagation();
          applyRender(k);
        });
      }
      ipcRenderer.invoke("mpv:get-render-preset").then((r) => {
        const cur = r && r.preset || "balanced";
        paintRender(cur);
        const p = RENDER_PRESETS.find((x) => x[0] === cur);
        renderDesc.textContent = p ? p[2] : "";
      }).catch(() => {
      });
      secRender.el.id = "sec-render";
      let _interpTimer = null;
      const pushInterp = () => {
        const payload = { enabled: interpEnabledToggle.checked, engine: engineSel.value, path: pathInput.value.trim() };
        if (_interpTimer) clearTimeout(_interpTimer);
        _interpTimer = setTimeout(() => {
          ipcRenderer.invoke("settings:set-interp", payload).catch((err) => log("set-interp failed", err));
        }, 300);
      };
      interpEnabledToggle.addEventListener("change", pushInterp);
      engineSel.addEventListener("change", pushInterp);
      pathInput.addEventListener("input", pushInterp);
      ipcRenderer.invoke("settings:get-interp").then((r) => {
        if (!r) return;
        interpEnabledToggle.checked = !!r.enabled;
        engineSel.value = r.engine || "auto";
        pathInput.value = r.path || "";
      }).catch((err) => log("get-interp failed", err));
      const secDiag = section("\u8BCA\u65AD\u4FE1\u606F");
      const diagBody = secDiag.body;
      const diagPre = document.createElement("pre");
      diagPre.style.cssText = "margin:0;padding:10px;background:rgba(0,0,0,.18);border-radius:8px;font-size:10.5px;line-height:1.55;color:var(--fnos-ui-text);white-space:pre-wrap;word-break:break-all;max-height:260px;overflow:auto;";
      diagPre.textContent = t("\u70B9\u51FB\u300C\u5237\u65B0\u300D\u52A0\u8F7D\u8BCA\u65AD\u4FE1\u606F\u2026");
      const diagBtns = document.createElement("div");
      diagBtns.style.cssText = "display:flex;gap:6px;padding:8px 0 0;";
      const diagRefresh = mkBtn("\u5237\u65B0", true);
      const diagCopy = mkBtn("\u590D\u5236", true);
      diagBtns.appendChild(diagRefresh);
      diagBtns.appendChild(diagCopy);
      const loadDiag = async () => {
        try {
          const r = await ipcRenderer.invoke("settings:diagnostics");
          if (!r || !r.ok) {
            diagPre.textContent = "\u8BCA\u65AD\u5931\u8D25\uFF1A" + (r && r.error || "\u672A\u77E5");
            return;
          }
          const lines = [];
          lines.push("== \u57FA\u672C\u4FE1\u606F ==");
          lines.push(`\u7248\u672C: ${r.version}${r.isPackaged ? " (\u6253\u5305\u7248)" : " (dev)"}`);
          lines.push(`App \u8DEF\u5F84: ${r.appPath}`);
          lines.push("");
          lines.push("== \u767B\u5F55\u4E0E NAS ==");
          lines.push(`NAS \u5730\u5740: ${r.domain}`);
          lines.push(`\u8D26\u53F7: ${r.account}  \u767B\u5F55\u65B9\u5F0F: ${r.loginType}  Token: ${r.hasToken ? "\u5DF2\u4FDD\u5B58" : "\u65E0"}`);
          lines.push(`\u8C46\u74E3\u540C\u6B65: ${r.doubanEnabled ? "\u5F00" : "\u5173"}${r.doubanLoggedIn ? "(\u5DF2\u767B\u5F55)" : ""}   Bangumi: ${r.bangumiEnabled ? "\u5F00" : "\u5173"}${r.bangumiHasToken ? "(\u6709Token)" : ""}`);
          lines.push("");
          lines.push("== \u64AD\u653E\u5668 ==");
          lines.push(`\u9ED8\u8BA4\u64AD\u653E\u5668: ${r.defaultPlayer}`);
          lines.push(`MPV \u8DEF\u5F84: ${r.mpvPath}   PotPlayer \u8DEF\u5F84: ${r.potPath}`);
          lines.push(`MPV \u914D\u7F6E\u76EE\u5F55: ${r.mpvConfigDir}`);
          lines.push("");
          lines.push("== MPV \u6E32\u67D3 ==");
          lines.push(`\u9ED8\u8BA4\u7740\u8272\u5668: ${r.mpvShader || "off"}   ICC \u6821\u8272: ${r.mpvIcc ? "\u5F00" : "\u5173"}`);
          lines.push("");
          lines.push("--- mpv-user.conf ---");
          lines.push(r.mpvUserConf || "(\u7A7A)");
          lines.push("");
          lines.push("== B\u7AD9\u5F39\u5E55 ==");
          lines.push(`\u641C\u7D22: ${r.biliSearchEnabled ? "\u5F00" : "\u5173"}  \u805A\u5408\u9608\u503C: ${r.biliAggregateThreshold}`);
          const bt = Array.isArray(r.danmakuBlockTypes) ? r.danmakuBlockTypes : [];
          lines.push(`\u5C4F\u853D\u7C7B\u578B: ${bt.length ? bt.join(", ") : "(\u65E0)"}`);
          lines.push(`\u5C4F\u853D\u8BCD: ${r.danmakuBlacklist ? r.danmakuBlacklist : "(\u65E0)"}`);
          lines.push("");
          lines.push("--- uosc_danmaku.conf ---");
          lines.push(r.danmakuConf || "(\u7A7A)");
          lines.push("");
          lines.push("== \u754C\u9762 / \u5176\u5B83 ==");
          lines.push(`\u6EDA\u8F6E\u6A2A\u6EDA: ${r.wheelHScroll ? "\u5F00" : "\u5173"}   \u8BE6\u60C5\u9875\u65E0\u76D2: ${r.detailBoxless ? "\u662F" : "\u5426"}`);
          lines.push(`\u767B\u5F55\u80CC\u666F: ${r.loginBgPath}`);
          lines.push(`\u66F4\u65B0\u6253\u70CA\u65F6\u95F4\u6233: ${r.updateDismissedAt ? String(r.updateDismissedAt) : "(\u65E0)"}`);
          diagPre.textContent = lines.join("\n");
        } catch (err) {
          diagPre.textContent = "\u8BCA\u65AD\u52A0\u8F7D\u5F02\u5E38\uFF1A" + String(err);
        }
      };
      diagRefresh.addEventListener("click", (e) => {
        e.stopPropagation();
        loadDiag();
      });
      diagCopy.addEventListener("click", (e) => {
        e.stopPropagation();
        const text = diagPre.textContent || "";
        if (navigator.clipboard) navigator.clipboard.writeText(text).catch(() => {
        });
      });
      diagBody.appendChild(diagPre);
      diagBody.appendChild(diagBtns);
      const dbgLabel = document.createElement("div");
      dbgLabel.style.cssText = "color:var(--fnos-ui-sec);font-size:10px;margin:0 0 8px;font-weight:700;text-transform:uppercase;letter-spacing:1.2px;";
      dbgLabel.textContent = t("\u8C03\u8BD5\u65E5\u5FD7");
      secDebugBody.appendChild(dbgLabel);
      let debugTarget = secDebugBody;
      const addDebugToggle = (label) => {
        const row = document.createElement("div");
        row.style.cssText = "display:flex;justify-content:space-between;align-items:center;padding:6px 6px;cursor:pointer;border-radius:6px;transition:background .12s;";
        row.onmouseenter = () => {
          row.style.background = "var(--fnos-ui-row-hover)";
        };
        row.onmouseleave = () => {
          row.style.background = "transparent";
        };
        const span = document.createElement("span");
        span.textContent = label;
        span.style.cssText = "color:var(--fnos-ui-text);font-weight:500;";
        const sw = document.createElement("input");
        sw.type = "checkbox";
        sw.style.cssText = "width:38px;height:21px;cursor:pointer;accent-color:var(--fnos-ui-accent);";
        row.appendChild(span);
        row.appendChild(sw);
        debugTarget.appendChild(row);
        return sw;
      };
      debugTarget = secDebugBody;
      const swDebug = addDebugToggle("\u542F\u7528\u8C03\u8BD5\u65E5\u5FD7\uFF08\u8BE6\u7EC6\u6A21\u5F0F\uFF09");
      swDebug.addEventListener("change", () => {
        ipcRenderer.invoke("settings:set-debug-enabled", swDebug.checked).catch((err) => log("set-debug-enabled failed", err));
      });
      const dbgFold = mkFold("\u7EC4\u4EF6\u65E5\u5FD7\uFF08\u6309\u7EC4\u4EF6\u5355\u72EC\u63A7\u5236\uFF09");
      secDebugBody.appendChild(dbgFold.fold);
      const dbgFoldBody = dbgFold.body;
      const debugHint = document.createElement("div");
      debugHint.style.cssText = "font-size:11px;color:var(--fnos-ui-sub);margin:6px 0 8px;line-height:1.5;";
      debugHint.textContent = t("\u5173\u95ED\u65F6\u63A7\u5236\u53F0\u4EC5\u663E\u793A \u8B66\u544A/\u9519\u8BEF\uFF1B\u5F00\u542F\u540E\u53EF\u5355\u72EC\u63A7\u5236\u5404\u7EC4\u4EF6\u662F\u5426\u8F93\u51FA\u8BE6\u7EC6\u65E5\u5FD7(INFO/DEBUG)\u3002");
      dbgFoldBody.appendChild(debugHint);
      debugTarget = dbgFoldBody;
      const debugComps = [
        ["douban", "\u8C46\u74E3\u540C\u6B65"],
        ["danmaku", "B\u7AD9\u5F39\u5E55"],
        ["mpv", "MPV \u64AD\u653E\u5668"],
        ["potplayer", "PotPlayer"],
        ["media", "\u64AD\u653E\u5668/\u5A92\u4F53"],
        ["embywall", "EmbyWall \u5899"]
      ];
      const swDebugComps = {};
      debugComps.forEach(([key, label]) => {
        const sw = addDebugToggle(label);
        swDebugComps[key] = sw;
        sw.addEventListener("change", () => {
          const cur = {};
          debugComps.forEach(([k]) => {
            cur[k] = !!swDebugComps[k].checked;
          });
          ipcRenderer.invoke("settings:set-debug-components", cur).catch((err) => log("set-debug-components failed", err));
        });
      });
      const logFooter = document.createElement("div");
      logFooter.style.cssText = "padding:10px 12px;flex-shrink:0;";
      const logDivider = document.createElement("div");
      logDivider.style.cssText = "height:1px;background:var(--fnos-ui-border);margin:0 0 8px;";
      logFooter.appendChild(logDivider);
      const logRow = document.createElement("div");
      logRow.style.cssText = "display:flex;gap:10px;align-items:center;flex-wrap:wrap;";
      const liveAuto = document.createElement("input");
      liveAuto.type = "checkbox";
      liveAuto.checked = true;
      liveAuto.style.cssText = "width:16px;height:16px;cursor:pointer;accent-color:var(--fnos-ui-accent);";
      const liveAutoLabel = document.createElement("label");
      liveAutoLabel.style.cssText = "display:flex;gap:5px;align-items:center;cursor:pointer;color:var(--fnos-ui-text);font-size:12px;font-weight:500;";
      liveAutoLabel.appendChild(liveAuto);
      liveAutoLabel.appendChild(document.createTextNode(t("\u81EA\u52A8\u5237\u65B0\uFF085 \u79D2\uFF09")));
      const liveBtn = mkBtn("\u5237\u65B0", true);
      logRow.appendChild(liveAutoLabel);
      logRow.appendChild(liveBtn);
      logFooter.appendChild(logRow);
      const livePre = document.createElement("pre");
      livePre.style.cssText = "margin:8px 0 0;padding:10px;border-radius:8px;background:var(--fnos-ui-input-bg);color:var(--fnos-ui-text);font-size:11px;line-height:1.5;max-height:300px;overflow:auto;white-space:pre-wrap;word-break:break-all;";
      livePre.textContent = "\u52A0\u8F7D\u4E2D\u2026";
      logFooter.appendChild(livePre);
      secDebug.el.appendChild(logFooter);
      const fetchLiveLog = () => {
        fetch("/app/fntvplus/api/logs?lines=300", { credentials: "include" }).then((r) => r.text()).then((txt) => {
          const stick = livePre.scrollTop + livePre.clientHeight >= livePre.scrollHeight - 30;
          livePre.textContent = txt || "(\u7A7A)";
          if (stick) livePre.scrollTop = livePre.scrollHeight;
        }).catch((e) => {
          livePre.textContent = "\u65E5\u5FD7\u8BFB\u53D6\u5931\u8D25: " + e;
        });
      };
      liveBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        fetchLiveLog();
      });
      fetchLiveLog();
      try {
        if (window.__fntvLiveLogTimer) clearInterval(window.__fntvLiveLogTimer);
        window.__fntvLiveLogTimer = window.setInterval(() => {
          if (liveAuto.checked) fetchLiveLog();
        }, 5e3);
      } catch (_) {
      }
      const secSkip = section("\u8DF3\u8FC7\u7247\u5934\u7247\u5C3E");
      secSkip.el.id = "sec-skip";
      const skipBody = secSkip.body;
      const skipDesc = document.createElement("div");
      skipDesc.textContent = t("\u81EA\u52A8\u52A0\u8F7D\u98DE\u725B/\u5F71\u7247\u5E93\u8DF3\u8FC7\u6570\u636E\uFF1B\u53EF\u5728\u64AD\u653E\u65F6\u663E\u793A\u300C\u8DF3\u8FC7\u7247\u5934/\u7247\u5C3E\u300D\u6309\u94AE\uFF0C\u6216\u5F00\u542F\u540E\u81EA\u52A8\u8DF3\u8FC7\u3002");
      skipDesc.style.cssText = "color:#9aa0a6;font-size:12px;line-height:1.5;margin-bottom:6px;";
      skipBody.appendChild(skipDesc);
      const skipRow = document.createElement("div");
      skipRow.style.cssText = "display:flex;justify-content:space-between;align-items:center;padding:8px 6px;margin-top:4px;cursor:pointer;border-radius:6px;transition:background .12s;";
      skipRow.onmouseenter = () => {
        skipRow.style.background = "var(--fnos-ui-row-hover)";
      };
      skipRow.onmouseleave = () => {
        skipRow.style.background = "transparent";
      };
      const skipLabel = document.createElement("span");
      skipLabel.textContent = t("\u81EA\u52A8\u8DF3\u8FC7\u7247\u5934\u7247\u5C3E");
      skipLabel.style.cssText = "color:var(--fnos-ui-text);font-weight:500;";
      const swSkip = document.createElement("input");
      swSkip.type = "checkbox";
      swSkip.style.cssText = "width:38px;height:21px;cursor:pointer;accent-color:var(--fnos-ui-accent);";
      skipRow.appendChild(skipLabel);
      skipRow.appendChild(swSkip);
      skipBody.appendChild(skipRow);
      swSkip.addEventListener("change", () => {
        ipcRenderer.invoke("settings:set-smart-skip-enabled", swSkip.checked).catch((err) => log("set-smart-skip-enabled failed", err));
      });
      ipcRenderer.invoke("settings:get-smart-skip-enabled").then((v) => {
        swSkip.checked = !!v;
      }).catch(() => {
        swSkip.checked = false;
      });
      const secGamepad = section("\u624B\u67C4\u8BBE\u7F6E");
      const secBodyGamepad = secGamepad.body;
      secBodyGamepad.style.cssText = "padding:14px 16px;flex:1 1 auto;display:flex;flex-direction:column;";
      const gpDesc = document.createElement("div");
      gpDesc.style.cssText = "font-size:11px;color:var(--fnos-ui-sub);line-height:1.5;margin-bottom:8px;";
      gpDesc.textContent = t("\u652F\u6301\u4F7F\u7528\u624B\u67C4\uFF08Xbox/PS/\u901A\u7528\uFF09\u9065\u63A7\uFF1A\u64AD\u653E\u4E2D\u63A7\u5236\u64AD\u653E\u5668\uFF08\u64AD\u653E\u6682\u505C/\u5FEB\u9000\u5FEB\u8FDB/\u500D\u901F/\u4E0B\u4E00\u96C6\uFF09\uFF0C\u672A\u64AD\u653E\u65F6\u5728\u5F71\u89C6\u754C\u9762\u5BFC\u822A\uFF08\u65B9\u5411\u952E/\u786E\u8BA4/\u8FD4\u56DE\uFF09\u3002\u53EF\u81EA\u5B9A\u4E49\u5404\u529F\u80FD\u5BF9\u5E94\u7684\u6309\u952E\u3002");
      secBodyGamepad.appendChild(gpDesc);
      const gpConnRow = document.createElement("div");
      gpConnRow.style.cssText = "display:flex;align-items:center;gap:8px;margin-bottom:8px;padding:7px 8px;border-radius:8px;background:var(--fnos-ui-input-bg)!important;border:1px solid var(--fnos-ui-border3);";
      const gpConnDot = document.createElement("span");
      gpConnDot.style.cssText = "width:9px;height:9px;border-radius:50%;background:var(--fnos-ui-warn);flex-shrink:0;";
      const gpConnText = document.createElement("span");
      gpConnText.style.cssText = "font-size:11px;color:var(--fnos-ui-text);flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;";
      gpConnText.textContent = t("\u672A\u68C0\u6D4B\u5230\u624B\u67C4\uFF08\u5148\u6309\u4E00\u4E0B\u624B\u67C4\u4EFB\u610F\u952E\u6FC0\u6D3B\uFF09");
      const gpDetectBtn = mkBtn("\u68C0\u6D4B", true);
      gpDetectBtn.style.cssText = (gpDetectBtn.style.cssText || "") + ";flex-shrink:0;";
      gpConnRow.appendChild(gpConnDot);
      gpConnRow.appendChild(gpConnText);
      gpConnRow.appendChild(gpDetectBtn);
      secBodyGamepad.appendChild(gpConnRow);
      const gpUpdateConn = () => {
        try {
          const gpApi2 = window.fntvGamepad;
          const r = gpApi2 && gpApi2.detectGamepad ? gpApi2.detectGamepad() : null;
          if (r && r.connected) {
            gpConnDot.style.background = "var(--fnos-ui-ok)";
            gpConnText.textContent = "\u5DF2\u8FDE\u63A5\uFF1A" + String(r.id || "\u624B\u67C4").slice(0, 60);
          } else {
            gpConnDot.style.background = "var(--fnos-ui-warn)";
            gpConnText.textContent = t("\u672A\u68C0\u6D4B\u5230\u624B\u67C4\uFF08\u5148\u6309\u4E00\u4E0B\u624B\u67C4\u4EFB\u610F\u952E\u6FC0\u6D3B\uFF09");
          }
        } catch {
        }
      };
      gpDetectBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        gpUpdateConn();
      });
      gpUpdateConn();
      const gpToggleRow = document.createElement("label");
      gpToggleRow.style.cssText = "display:flex;justify-content:space-between;align-items:center;padding:8px 6px;cursor:pointer;border-radius:6px;margin-bottom:8px;";
      const gpToggleSpan = document.createElement("span");
      gpToggleSpan.textContent = t("\u542F\u7528\u624B\u67C4\u63A7\u5236");
      gpToggleSpan.style.cssText = "color:var(--fnos-ui-text);font-weight:500;";
      const gpToggle = document.createElement("input");
      gpToggle.type = "checkbox";
      gpToggle.style.cssText = "width:38px;height:21px;cursor:pointer;accent-color:var(--fnos-ui-accent);";
      gpToggleRow.appendChild(gpToggleSpan);
      gpToggleRow.appendChild(gpToggle);
      secBodyGamepad.appendChild(gpToggleRow);
      const gpDirNote = document.createElement("div");
      gpDirNote.style.cssText = "font-size:10.5px;color:var(--fnos-ui-sub);line-height:1.6;margin:2px 6px 6px;padding:6px 8px;border-left:3px solid var(--fnos-ui-accent);background:var(--fnos-ui-input-bg)!important;border-radius:4px;";
      gpDirNote.innerHTML = '\u56FA\u5B9A\u63A7\u5236\uFF1A<b style="color:var(--fnos-ui-text)">\u5341\u5B57\u952E / \u5DE6\u6447\u6746</b> = \u754C\u9762\u65B9\u5411\u79FB\u52A8\uFF08\u64AD\u653E\u4E2D\u5DE6\u53F3 = \u5FEB\u9000/\u5FEB\u8FDB 5s\uFF09\uFF0C<b style="color:var(--fnos-ui-text)">A</b> = \u786E\u8BA4/\u64AD\u653E\u6682\u505C\uFF0C<b style="color:var(--fnos-ui-text)">B</b> = \u8FD4\u56DE\u3002\u4EE5\u4E0B\u6309\u952E\u6620\u5C04\u53EF\u81EA\u5B9A\u4E49\uFF1A';
      secBodyGamepad.appendChild(gpDirNote);
      const gpRows = [];
      const gpBtnOptions = [
        { value: "A", label: "A" },
        { value: "B", label: "B" },
        { value: "X", label: "X" },
        { value: "Y", label: "Y" },
        { value: "LB", label: "LB\uFF08\u5DE6\u80A9\u952E\uFF09" },
        { value: "RB", label: "RB\uFF08\u53F3\u80A9\u952E\uFF09" },
        { value: "LT", label: "LT\uFF08\u5DE6\u6273\u673A\uFF09" },
        { value: "RT", label: "RT\uFF08\u53F3\u6273\u673A\uFF09" },
        { value: "START", label: "Start" },
        { value: "BACK", label: "Back / Select" }
      ];
      const gpBuildRow = (label, funcId, select, defaultBtn) => {
        const row = document.createElement("div");
        row.style.cssText = "display:flex;justify-content:space-between;align-items:center;padding:7px 6px;border-radius:6px;";
        const span = document.createElement("span");
        const zhRowLabel = defaultBtn ? label + `\uFF08\u9ED8\u8BA4 ${defaultBtn}\uFF09` : label;
        span.textContent = t(zhRowLabel);
        span.style.cssText = "color:var(--fnos-ui-text);font-size:12.5px;";
        select.style.cssText = "width:150px;height:28px;font-size:11.5px;color:var(--fnos-ui-text);background:var(--fnos-ui-input-bg);border:1px solid var(--fnos-ui-border);border-radius:6px;padding:2px 6px;box-sizing:border-box;";
        row.appendChild(span);
        row.appendChild(select);
        secBodyGamepad.appendChild(row);
        gpRows.push({ id: funcId, select });
      };
      const gpPlayTitle = document.createElement("div");
      gpPlayTitle.style.cssText = "font-size:11px;font-weight:700;color:var(--fnos-ui-accent);margin:10px 0 4px;";
      gpPlayTitle.textContent = t("\u64AD\u653E\u63A7\u5236\uFF08\u64AD\u653E\u4E2D\u751F\u6548\uFF09");
      secBodyGamepad.appendChild(gpPlayTitle);
      const gpSelect = () => {
        const s = document.createElement("select");
        for (const o of gpBtnOptions) {
          const op = document.createElement("option");
          op.value = o.value;
          op.textContent = t(o.label);
          s.appendChild(op);
        }
        return s;
      };
      const gpPlayPauseSel = gpSelect();
      gpBuildRow("\u64AD\u653E / \u6682\u505C", "playPause", gpPlayPauseSel, "A");
      const gpSeekBackSel = gpSelect();
      gpBuildRow("\u5FEB\u9000 (5s)", "seekBack", gpSeekBackSel, "LB");
      const gpSeekFwdSel = gpSelect();
      gpBuildRow("\u5FEB\u8FDB (5s)", "seekFwd", gpSeekFwdSel, "RB");
      const gpSpeedDownSel = gpSelect();
      gpBuildRow("\u500D\u901F -", "speedDown", gpSpeedDownSel, "LT");
      const gpSpeedUpSel = gpSelect();
      gpBuildRow("\u500D\u901F +", "speedUp", gpSpeedUpSel, "RT");
      const gpNextSel = gpSelect();
      gpBuildRow("\u4E0B\u4E00\u96C6", "next", gpNextSel, "Y");
      const gpNavTitle = document.createElement("div");
      gpNavTitle.style.cssText = "font-size:11px;font-weight:700;color:var(--fnos-ui-accent);margin:10px 0 4px;";
      gpNavTitle.textContent = t("\u754C\u9762\u5BFC\u822A\uFF08\u672A\u64AD\u653E\u65F6\u751F\u6548\uFF09");
      secBodyGamepad.appendChild(gpNavTitle);
      const gpBackSel = gpSelect();
      gpBuildRow("\u8FD4\u56DE / \u5173\u95ED", "navBack", gpBackSel, "B");
      const gpSelectSel = gpSelect();
      gpBuildRow("\u52FE\u9009 / \u5F00\u5173", "navSelect", gpSelectSel, "X");
      const gpAdvParams = [
        { key: "stickDeadzone", label: "\u6447\u6746\u6B7B\u533A\uFF08\u5F52\u96F6\u9608\u503C\uFF09", min: 0.1, max: 0.5, step: 0.05, fmt: (v) => v.toFixed(2) },
        { key: "directionThreshold", label: "\u65B9\u5411\u89E6\u53D1\u9608\u503C", min: 0.2, max: 0.8, step: 0.05, fmt: (v) => v.toFixed(2) },
        { key: "repeatDelay", label: "\u957F\u6309\u8FDE\u8DF3\u5EF6\u8FDF (ms)", min: 100, max: 800, step: 20, fmt: (v) => String(Math.round(v)) },
        { key: "repeatInterval", label: "\u8FDE\u8DF3\u95F4\u9694 (ms)", min: 50, max: 400, step: 10, fmt: (v) => String(Math.round(v)) }
      ];
      const gpAdvTitle = document.createElement("div");
      gpAdvTitle.style.cssText = "font-size:11px;font-weight:700;color:var(--fnos-ui-accent);margin:10px 0 4px;cursor:pointer;user-select:none;";
      gpAdvTitle.textContent = t("\u25B6 \u9AD8\u7EA7\u8BBE\u7F6E\uFF08\u7075\u654F\u5EA6 / \u8FDE\u8DF3\uFF09");
      const gpAdvBody = document.createElement("div");
      gpAdvBody.style.cssText = "display:none;";
      gpAdvTitle.addEventListener("click", () => {
        const show = gpAdvBody.style.display !== "block";
        gpAdvBody.style.display = show ? "block" : "none";
        gpAdvTitle.textContent = (show ? "\u25BC " : "\u25B6 ") + t("\u9AD8\u7EA7\u8BBE\u7F6E\uFF08\u7075\u654F\u5EA6 / \u8FDE\u8DF3\uFF09");
      });
      secBodyGamepad.appendChild(gpAdvTitle);
      secBodyGamepad.appendChild(gpAdvBody);
      const gpAdvRanges = {};
      const gpAdvVals = {};
      for (const it of gpAdvParams) {
        const row = document.createElement("div");
        row.style.cssText = "display:flex;align-items:center;gap:8px;padding:5px 6px;";
        const span = document.createElement("span");
        span.textContent = t(it.label);
        span.style.cssText = "color:var(--fnos-ui-text);font-size:11.5px;flex:1;min-width:0;";
        const val = document.createElement("span");
        val.style.cssText = "color:var(--fnos-ui-sec);font-size:11px;min-width:36px;text-align:right;";
        const range = document.createElement("input");
        range.type = "range";
        range.min = String(it.min);
        range.max = String(it.max);
        range.step = String(it.step);
        range.style.cssText = "width:110px;accent-color:var(--fnos-ui-accent);";
        range.addEventListener("input", () => {
          val.textContent = it.fmt(parseFloat(range.value));
        });
        row.appendChild(span);
        row.appendChild(range);
        row.appendChild(val);
        gpAdvBody.appendChild(row);
        gpAdvRanges[it.key] = range;
        gpAdvVals[it.key] = val;
      }
      const gpAdvHint = document.createElement("div");
      gpAdvHint.style.cssText = "font-size:10px;color:var(--fnos-ui-sub);margin:2px 6px 0;line-height:1.5;";
      gpAdvHint.textContent = t("\u6B7B\u533A\u8D8A\u5927\u6447\u6746\u9700\u63A8\u8D8A\u5927\u529B\u624D\u54CD\u5E94\uFF1B\u65B9\u5411\u9608\u503C\u540C\u7406\u3002\u957F\u6309\u5EF6\u8FDF/\u8FDE\u8DF3\u95F4\u9694\u63A7\u5236\u767D\u6846\u8FDE\u7EED\u79FB\u52A8\u8282\u594F\uFF08\u4EC5\u7126\u70B9\u5BFC\u822A\u65F6\uFF09\u3002\u4FDD\u5B58\u540E\u7ACB\u5373\u751F\u6548\u3002");
      gpAdvBody.appendChild(gpAdvHint);
      const gpBtns = document.createElement("div");
      gpBtns.style.cssText = "display:flex;gap:6px;margin-top:12px;";
      const gpSaveBtn = mkBtn("\u4FDD\u5B58", true);
      const gpResetBtn = mkBtn("\u6062\u590D\u9ED8\u8BA4", true);
      gpBtns.appendChild(gpSaveBtn);
      gpBtns.appendChild(gpResetBtn);
      secBodyGamepad.appendChild(gpBtns);
      const gpStatus = document.createElement("div");
      gpStatus.style.cssText = "font-size:11px;color:var(--fnos-ui-sub);margin-top:6px;min-height:14px;";
      secBodyGamepad.appendChild(gpStatus);
      const gpApplyConfig = (cfg) => {
        if (!cfg) return;
        gpToggle.checked = !!cfg.enabled;
        const bind = cfg.bindings || {};
        for (const r of gpRows) {
          const val = bind[r.id] || "";
          if (gpBtnOptions.some((o) => o.value === val)) r.select.value = val;
          else r.select.selectedIndex = 0;
        }
        for (const it of gpAdvParams) {
          const v = cfg[it.key];
          const def = gpApi && gpApi.advDefaults ? gpApi.advDefaults[it.key] : void 0;
          const val = typeof v === "number" && Number.isFinite(v) ? v : typeof def === "number" ? def : (it.min + it.max) / 2;
          const clamped = Math.min(it.max, Math.max(it.min, val));
          gpAdvRanges[it.key].value = String(clamped);
          gpAdvVals[it.key].textContent = it.fmt(clamped);
        }
      };
      window.fntvGamepad = window.fntvGamepad || {};
      const gpApi = window.fntvGamepad;
      if (gpApi && gpApi.getConfig) gpApplyConfig(gpApi.getConfig());
      gpSaveBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        try {
          const cfg = gpApi && gpApi.getConfig ? gpApi.getConfig() : { enabled: true, bindings: {} };
          const bindings = { ...cfg.bindings || {} };
          for (const r of gpRows) bindings[r.id] = r.select.value;
          const byBtn = {};
          for (const [id, btn] of Object.entries(bindings)) {
            (byBtn[btn] = byBtn[btn] || []).push(id);
          }
          const conflicts = Object.entries(byBtn).filter(([, ids]) => ids.length > 1);
          if (conflicts.length) {
            const names = window.fntvGamepad && window.fntvGamepad.funcs ? window.fntvGamepad.funcs : [];
            const desc = conflicts.map(([btn, ids]) => {
              const labels = ids.map((id) => (names.find((f) => f.id === id) || {}).label || id);
              return `\u3010${btn}\u3011${labels.join(" / ")}`;
            }).join("\uFF1B");
            gpStatus.textContent = "\u26A0 \u6309\u952E\u51B2\u7A81\uFF1A" + desc + "\u3002\u8BF7\u6539\u7ED1\u540E\u518D\u4FDD\u5B58\u3002";
            gpStatus.style.color = "var(--fnos-ui-warn)";
            return;
          }
          const adv = {};
          for (const it of gpAdvParams) adv[it.key] = parseFloat(gpAdvRanges[it.key].value);
          const next = { enabled: gpToggle.checked, bindings, ...adv };
          if (gpApi && gpApi.saveConfig) {
            gpApi.saveConfig(next);
            gpStatus.textContent = t("\u5DF2\u4FDD\u5B58 \u2713 \u7ACB\u5373\u751F\u6548");
            gpStatus.style.color = "var(--fnos-ui-ok)";
            gpUpdateConn();
          } else {
            gpStatus.textContent = t("\u4FDD\u5B58\u5931\u8D25\uFF1A\u624B\u67C4\u63D2\u4EF6\u672A\u5C31\u7EEA");
            gpStatus.style.color = "var(--fnos-ui-warn)";
          }
        } catch (err) {
          gpStatus.textContent = "\u4FDD\u5B58\u5931\u8D25\uFF1A" + String((err == null ? void 0 : err.message) || err);
          gpStatus.style.color = "var(--fnos-ui-warn)";
        }
      });
      gpResetBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        try {
          if (gpApi && gpApi.resetConfig) gpApi.resetConfig();
          if (gpApi && gpApi.getConfig) gpApplyConfig(gpApi.getConfig());
          gpStatus.textContent = t("\u5DF2\u6062\u590D\u9ED8\u8BA4 \u2713");
          gpStatus.style.color = "var(--fnos-ui-ok)";
        } catch (err) {
          gpStatus.textContent = "\u91CD\u7F6E\u5931\u8D25\uFF1A" + String((err == null ? void 0 : err.message) || err);
          gpStatus.style.color = "var(--fnos-ui-warn)";
        }
      });
      const secAbout = section();
      const secBodyAbout = secAbout.body;
      secBodyAbout.style.cssText = "padding:18px 16px;flex:1 1 auto;display:flex;flex-direction:column;align-items:center;text-align:center;gap:10px;";
      const aboutTitle = document.createElement("div");
      aboutTitle.style.cssText = "font-size:22px;font-weight:800;color:var(--fnos-ui-pill-text);";
      aboutTitle.textContent = t("\u{1F3AC} \u98DE\u725B\u5F71\u89C6");
      secBodyAbout.appendChild(aboutTitle);
      const aboutAuthor = document.createElement("div");
      aboutAuthor.style.cssText = "font-size:13px;font-weight:600;color:var(--fnos-ui-sec);margin-bottom:4px;";
      aboutAuthor.textContent = "YDMY007";
      secBodyAbout.appendChild(aboutAuthor);
      const aboutDesc = document.createElement("div");
      aboutDesc.style.cssText = "font-size:13px;line-height:1.9;color:var(--fnos-ui-text);opacity:.82;max-width:440px;";
      aboutDesc.textContent = t("\u57FA\u4E8E\u98DE\u725B\u5F71\u89C6\uFF08fnOS TV\uFF09\u6253\u9020\u7684\u589E\u5F3A\u684C\u9762\u5BA2\u6237\u7AEF\uFF0C\u91C7\u7528 Electron + \u4E9A\u514B\u529B\u73BB\u7483 UI\u3002\u652F\u6301 MPV \u64AD\u653E\u5668\u3001B\u7AD9\u5F39\u5E55\u3001\u81EA\u5B9A\u4E49\u900F\u660E\u5EA6\u4E0E\u6A21\u7CCA\u6548\u679C\u3002");
      secBodyAbout.appendChild(aboutDesc);
      const aboutVer = document.createElement("div");
      aboutVer.id = "fnos-about-version";
      aboutVer.style.cssText = "font-size:12.5px;color:var(--fnos-ui-muted);margin-top:2px;";
      aboutVer.textContent = t("\u7248\u672C\uFF1A\u83B7\u53D6\u4E2D\u2026");
      secBodyAbout.appendChild(aboutVer);
      try {
        ipcRenderer.send("get-version");
        ipcRenderer.once("version-info", (_e, info) => {
          if (info && info.version) aboutVer.textContent = "\u7248\u672C\uFF1Av" + info.version;
        });
      } catch (_) {
      }
      const aboutLink = document.createElement("a");
      aboutLink.href = ABOUT_LINK_URL;
      aboutLink.textContent = t("\u{1F517} GitHub \u9879\u76EE\u5730\u5740");
      aboutLink.style.cssText = "display:inline-block;font-size:13px;font-weight:700;color:var(--fnos-ui-pill-text);text-decoration:none;padding:8px 20px;border-radius:10px;background:var(--fnos-ui-pill-bg)!important;border:1px solid var(--fnos-ui-pill-border);transition:background .15s,transform .1s;margin-top:6px;cursor:pointer;";
      aboutLink.addEventListener("click", async (e) => {
        e.preventDefault();
        e.stopPropagation();
        try {
          await ipcRenderer.invoke("app:open-external", ABOUT_LINK_URL);
        } catch (_) {
        }
      });
      aboutLink.onmouseenter = () => {
        aboutLink.style.transform = "scale(1.03)";
        aboutLink.style.background = "var(--fnos-ui-pill-hover)!important";
        aboutLink.style.color = "#fff";
      };
      aboutLink.onmouseleave = () => {
        aboutLink.style.transform = "";
        aboutLink.style.background = "var(--fnos-ui-pill-bg)!important";
        aboutLink.style.color = "var(--fnos-ui-pill-text)";
      };
      secBodyAbout.appendChild(aboutLink);
      const secAppearance = section("\u5916\u89C2");
      const secBodyAppearance = secAppearance.body;
      secBodyAppearance.style.cssText = "padding:8px 12px 12px;flex:1 1 auto;display:flex;flex-direction:column;";
      themeRow.style.cssText += "margin-bottom:6px;";
      secBodyAppearance.appendChild(themeRow);
      secBodyAppearance.appendChild(buildAppearanceControls());
      const secSystem = section("\u7CFB\u7EDF\u684C\u9762");
      const secBodySystem = secSystem.body;
      secBodySystem.style.cssText = "padding:14px 16px;flex:1 1 auto;display:flex;flex-direction:column;";
      const sysDesc = document.createElement("div");
      sysDesc.style.cssText = "font-size:11px;color:var(--fnos-ui-sub);line-height:1.5;margin-bottom:8px;";
      sysDesc.textContent = "\u300C\u5207\u6362\u7CFB\u7EDF\u9875\u9762\u300D\u4F1A\u8DF3\u5230\u98DE\u725B\u539F\u751F NAS \u7CFB\u7EDF\u684C\u9762\u3002\u6BCF\u4E2A\u4EBA\u7684\u7CFB\u7EDF Web \u7AEF\u53E3\u53EF\u80FD\u4E0D\u540C\uFF08\u9ED8\u8BA4 5666\uFF0C\u4F46\u90FD\u80FD\u6539\uFF09\uFF0C\u4E0D\u4E00\u5B9A\u548C\u5F71\u89C6\u5A92\u4F53\u7AEF\u53E3\u4E00\u81F4\u3002\u7559\u7A7A=\u81EA\u52A8\uFF08\u7528\u5F53\u524D\u5F71\u89C6\u8FDE\u63A5\u7684\u540C\u7AEF\u53E3\u6839\u8DEF\u5F84\uFF09\uFF1B\u82E5\u684C\u9762\u5728\u522B\u7684\u7AEF\u53E3\uFF0C\u8BF7\u586B\u5B8C\u6574\u5730\u5740\uFF0C\u5982 https://192.168.1.50:5666\u3002";
      secBodySystem.appendChild(sysDesc);
      const sysInput = document.createElement("input");
      sysInput.type = "text";
      sysInput.placeholder = "\u7559\u7A7A=\u81EA\u52A8\uFF1B\u6216\u586B\u7CFB\u7EDF\u684C\u9762\u5B8C\u6574\u5730\u5740\uFF0C\u5982 https://192.168.1.50:5666";
      sysInput.style.cssText = "width:100%;height:32px;font-size:11px;color:var(--fnos-ui-text);background:var(--fnos-ui-input-bg);border:1px solid var(--fnos-ui-border);border-radius:7px;padding:6px 8px;box-sizing:border-box;margin-bottom:8px;";
      secBodySystem.appendChild(sysInput);
      const sysBtns = document.createElement("div");
      sysBtns.style.cssText = "display:flex;gap:6px;";
      const sysSaveBtn = mkBtn("\u4FDD\u5B58", true);
      const sysResetBtn = mkBtn("\u91CD\u7F6E\u4E3A\u81EA\u52A8", true);
      sysBtns.appendChild(sysSaveBtn);
      sysBtns.appendChild(sysResetBtn);
      secBodySystem.appendChild(sysBtns);
      const sysStatus = document.createElement("div");
      sysStatus.style.cssText = "font-size:11px;color:var(--fnos-ui-sub);margin-top:6px;min-height:14px;";
      secBodySystem.appendChild(sysStatus);
      sysSaveBtn.addEventListener("click", async (e) => {
        e.stopPropagation();
        try {
          const val = sysInput.value.trim();
          const r = await ipcRenderer.invoke("settings:set-system-page-url", val);
          if (!r || r.ok !== false) {
            sysStatus.textContent = val ? "\u5DF2\u4FDD\u5B58\uFF1A" + val : "\u5DF2\u8BBE\u4E3A\u81EA\u52A8\uFF08\u5F53\u524D\u5F71\u89C6\u8FDE\u63A5\u6839\u8DEF\u5F84\uFF09";
            sysStatus.style.color = "var(--fnos-ui-ok)";
          } else {
            sysStatus.textContent = t("\u4FDD\u5B58\u5931\u8D25");
            sysStatus.style.color = "var(--fnos-ui-warn)";
          }
        } catch {
          sysStatus.textContent = t("\u4FDD\u5B58\u5931\u8D25");
          sysStatus.style.color = "var(--fnos-ui-warn)";
        }
      });
      sysResetBtn.addEventListener("click", async (e) => {
        e.stopPropagation();
        sysInput.value = "";
        try {
          const r = await ipcRenderer.invoke("settings:set-system-page-url", "");
          if (!r || r.ok !== false) {
            sysStatus.textContent = t("\u5DF2\u91CD\u7F6E\u4E3A\u81EA\u52A8\uFF08\u5F53\u524D\u5F71\u89C6\u8FDE\u63A5\u6839\u8DEF\u5F84\uFF09");
            sysStatus.style.color = "var(--fnos-ui-ok)";
          }
        } catch {
          sysStatus.textContent = t("\u91CD\u7F6E\u5931\u8D25");
          sysStatus.style.color = "var(--fnos-ui-warn)";
        }
      });
      (async () => {
        try {
          const g = await ipcRenderer.invoke("settings:get-system-page-url");
          if (g && typeof g.url === "string") sysInput.value = g.url;
        } catch {
        }
      })();
      const secCustomProxy = section("\u81EA\u5B9A\u4E49\u4EE3\u7406");
      const secBodyCustomProxy = secCustomProxy.body;
      secBodyCustomProxy.style.cssText = "padding:14px 16px;flex:1 1 auto;display:flex;flex-direction:column;";
      const cpDesc = document.createElement("div");
      cpDesc.style.cssText = "font-size:11px;color:var(--fnos-ui-sub);line-height:1.5;margin-bottom:8px;";
      cpDesc.textContent = t("\u4E3A Bangumi \u6BCF\u65E5\u653E\u9001\u3001TMDB\uFF08\u5F71\u89C6\u53D1\u73B0/\u6D77\u62A5\uFF09\u7B49\u6570\u636E\u6E90\u6307\u5B9A\u4EE3\u7406\u5165\u53E3\u3002\u652F\u6301 HTTP / HTTPS / SOCKS5\uFF0C\u53EF\u586B\u8D26\u53F7\u5BC6\u7801\u9274\u6743\u3002\u4F18\u5148\u7EA7\u4F4E\u4E8E\u73AF\u5883\u53D8\u91CF HTTPS_PROXY\uFF08\u5DF2\u8BBE\u73AF\u5883\u53D8\u91CF\u5219\u5B83\u5148\u751F\u6548\uFF09\u3002\u5F00\u542F\u5F00\u5173\u5E76\u586B\u5199\u5730\u5740\u540E\u624D\u751F\u6548\u3002");
      secBodyCustomProxy.appendChild(cpDesc);
      const cpToggleRow = document.createElement("label");
      cpToggleRow.style.cssText = "display:flex;justify-content:space-between;align-items:center;padding:8px 6px;cursor:pointer;border-radius:6px;margin-bottom:8px;";
      const cpToggleSpan = document.createElement("span");
      cpToggleSpan.textContent = t("\u542F\u7528\u81EA\u5B9A\u4E49\u4EE3\u7406");
      cpToggleSpan.style.cssText = "color:var(--fnos-ui-text);font-weight:500;";
      const cpToggle = document.createElement("input");
      cpToggle.type = "checkbox";
      cpToggle.style.cssText = "width:38px;height:21px;cursor:pointer;accent-color:var(--fnos-ui-accent);";
      cpToggleRow.appendChild(cpToggleSpan);
      cpToggleRow.appendChild(cpToggle);
      secBodyCustomProxy.appendChild(cpToggleRow);
      const cpRow1 = document.createElement("div");
      cpRow1.style.cssText = "display:flex;gap:6px;margin-bottom:8px;";
      const cpType = document.createElement("select");
      cpType.style.cssText = "height:32px;font-size:11px;color:var(--fnos-ui-text);background:var(--fnos-ui-input-bg);border:1px solid var(--fnos-ui-border);border-radius:7px;padding:4px 6px;box-sizing:border-box;";
      const cpTypeOpts = [["https", "HTTPS"], ["http", "HTTP"], ["socks5", "SOCKS5"]];
      cpTypeOpts.forEach(([v, t2]) => {
        const o = document.createElement("option");
        o.value = v;
        o.textContent = t2;
        cpType.appendChild(o);
      });
      const cpAddr = document.createElement("input");
      cpAddr.type = "text";
      cpAddr.placeholder = t("\u4E3B\u673A:\u7AEF\u53E3\uFF0C\u5982 127.0.0.1:7890");
      cpAddr.style.cssText = "flex:1 1 auto;min-width:0;height:32px;font-size:11px;color:var(--fnos-ui-text);background:var(--fnos-ui-input-bg);border:1px solid var(--fnos-ui-border);border-radius:7px;padding:6px 8px;box-sizing:border-box;";
      cpRow1.appendChild(cpType);
      cpRow1.appendChild(cpAddr);
      secBodyCustomProxy.appendChild(cpRow1);
      const cpRow2 = document.createElement("div");
      cpRow2.style.cssText = "display:flex;gap:6px;margin-bottom:8px;";
      const cpUser = document.createElement("input");
      cpUser.type = "text";
      cpUser.placeholder = t("\u8D26\u53F7\uFF08\u53EF\u9009\uFF09");
      cpUser.style.cssText = "flex:1 1 auto;min-width:0;height:32px;font-size:11px;color:var(--fnos-ui-text);background:var(--fnos-ui-input-bg);border:1px solid var(--fnos-ui-border);border-radius:7px;padding:6px 8px;box-sizing:border-box;";
      const cpPass = document.createElement("input");
      cpPass.type = "password";
      cpPass.placeholder = t("\u5BC6\u7801\uFF08\u53EF\u9009\uFF09");
      cpPass.style.cssText = "flex:1 1 auto;min-width:0;height:32px;font-size:11px;color:var(--fnos-ui-text);background:var(--fnos-ui-input-bg);border:1px solid var(--fnos-ui-border);border-radius:7px;padding:6px 8px;box-sizing:border-box;";
      cpRow2.appendChild(cpUser);
      cpRow2.appendChild(cpPass);
      secBodyCustomProxy.appendChild(cpRow2);
      function buildCpUrl() {
        const type = cpType.value || "https";
        const addr = cpAddr.value.trim();
        if (!addr) return "";
        const user = cpUser.value.trim();
        const pass = cpPass.value;
        const auth = user || pass ? encodeURIComponent(user) + ":" + encodeURIComponent(pass) + "@" : "";
        return type + "://" + auth + addr;
      }
      const cpBtns = document.createElement("div");
      cpBtns.style.cssText = "display:flex;gap:6px;";
      const cpSaveBtn = mkBtn("\u4FDD\u5B58", true);
      const cpTestBtn = mkBtn("\u6D4B\u8BD5\u8FDE\u63A5", true);
      const cpResetBtn = mkBtn("\u5173\u95ED\u4EE3\u7406", true);
      cpBtns.appendChild(cpSaveBtn);
      cpBtns.appendChild(cpTestBtn);
      cpBtns.appendChild(cpResetBtn);
      secBodyCustomProxy.appendChild(cpBtns);
      const cpStatus = document.createElement("div");
      cpStatus.style.cssText = "font-size:11px;color:var(--fnos-ui-sub);margin-top:6px;min-height:14px;";
      secBodyCustomProxy.appendChild(cpStatus);
      function cpSetStatus(msg, ok) {
        cpStatus.textContent = msg;
        cpStatus.style.color = ok === null ? "var(--fnos-ui-sub)" : ok ? "var(--fnos-ui-ok)" : "var(--fnos-ui-warn)";
      }
      cpSaveBtn.addEventListener("click", async (e) => {
        e.stopPropagation();
        try {
          const url = buildCpUrl();
          if (cpToggle.checked && !url) {
            cpSetStatus("\u5DF2\u542F\u7528\u4F46\u672A\u586B\u5199\u4E3B\u673A:\u7AEF\u53E3\uFF08\u4E0D\u751F\u6548\uFF09", false);
            return;
          }
          await ipcRenderer.invoke("settings:set-custom-proxy", cpToggle.checked, url);
          cpSetStatus(cpToggle.checked && url ? "\u5DF2\u4FDD\u5B58\u5E76\u542F\u7528\uFF1A" + url : "\u5DF2\u5173\u95ED\u81EA\u5B9A\u4E49\u4EE3\u7406", true);
        } catch {
          cpSetStatus("\u4FDD\u5B58\u5931\u8D25", false);
        }
      });
      cpTestBtn.addEventListener("click", async (e) => {
        e.stopPropagation();
        const url = buildCpUrl();
        if (!url) {
          cpSetStatus("\u8BF7\u5148\u586B\u5199\u4E3B\u673A:\u7AEF\u53E3", false);
          return;
        }
        cpSetStatus("\u6D4B\u8BD5\u4E2D\u2026", null);
        cpTestBtn.disabled = true;
        try {
          const r = await ipcRenderer.invoke("settings:test-custom-proxy", true, url);
          if (r && r.ok) cpSetStatus("\u6D4B\u8BD5" + (r.info ? "\uFF1A" + r.info : "\u901A\u8FC7"), true);
          else cpSetStatus("\u6D4B\u8BD5\u5931\u8D25\uFF1A" + (r && r.error || "\u672A\u77E5"), false);
        } catch (err) {
          cpSetStatus("\u6D4B\u8BD5\u5F02\u5E38\uFF1A" + String(err && err.message || err), false);
        } finally {
          cpTestBtn.disabled = false;
        }
      });
      cpResetBtn.addEventListener("click", async (e) => {
        e.stopPropagation();
        cpToggle.checked = false;
        cpType.value = "https";
        cpAddr.value = "";
        cpUser.value = "";
        cpPass.value = "";
        try {
          await ipcRenderer.invoke("settings:set-custom-proxy", false, "");
          cpSetStatus("\u5DF2\u5173\u95ED\u81EA\u5B9A\u4E49\u4EE3\u7406", true);
        } catch {
          cpSetStatus("\u91CD\u7F6E\u5931\u8D25", false);
        }
      });
      (async () => {
        try {
          const g = await ipcRenderer.invoke("settings:get-custom-proxy");
          if (g) {
            cpToggle.checked = !!g.enabled;
            const u = typeof g.proxyUrl === "string" ? g.proxyUrl.trim() : "";
            if (u) {
              let rest = u;
              const m = rest.match(/^([a-zA-Z0-9]+):\/\/(.*)$/);
              if (m) {
                const scheme = m[1].toLowerCase();
                cpType.value = scheme.indexOf("socks") === 0 ? "socks5" : scheme === "http" ? "http" : "https";
                rest = m[2];
              }
              const am = rest.match(/^([^@]+)@(.+)$/);
              if (am) {
                const up = am[1];
                rest = am[2];
                const c = up.indexOf(":");
                if (c >= 0) {
                  cpUser.value = decodeURIComponent(up.slice(0, c));
                  cpPass.value = decodeURIComponent(up.slice(c + 1));
                } else {
                  cpUser.value = decodeURIComponent(up);
                }
              }
              cpAddr.value = rest;
            }
          }
        } catch {
        }
      })();
      const secCarousel = section("\u8F6E\u64AD\u56FE Logo");
      const secBodyCarousel = secCarousel.body;
      secBodyCarousel.style.cssText = "padding:14px 16px;flex:1 1 auto;display:flex;flex-direction:column;";
      const carouselLogoDesc = document.createElement("div");
      carouselLogoDesc.style.cssText = "font-size:11px;color:var(--fnos-ui-sub);line-height:1.5;margin-bottom:8px;";
      carouselLogoDesc.textContent = t("\u5F00\u542F\u540E\uFF0C\u9996\u9875\u8F6E\u64AD\u56FE\u53F3\u4FA7\u7684\u6587\u5B57\u6807\u9898\u4F1A\u88AB\u66FF\u6362\u4E3A TMDB \u7684\u900F\u660E Logo \u56FE\uFF08\u4EC5\u5F53\u8BE5\u5267\u96C6\u5728 TMDB \u6709\u900F\u660E Logo \u65F6\uFF09\u3002\u5173\u95ED\u5219\u4FDD\u7559\u539F\u59CB\u6587\u5B57\u6807\u9898\u3002");
      secBodyCarousel.appendChild(carouselLogoDesc);
      const swLogo = document.createElement("input");
      swLogo.type = "checkbox";
      swLogo.style.cssText = "width:38px;height:21px;cursor:pointer;accent-color:var(--fnos-ui-accent);";
      const swLogoRow = document.createElement("label");
      swLogoRow.style.cssText = "display:flex;justify-content:space-between;align-items:center;padding:8px 6px;cursor:pointer;border-radius:6px;";
      const swLogoSpan = document.createElement("span");
      swLogoSpan.textContent = t("\u8F6E\u64AD\u56FE\u6807\u9898\u66FF\u6362\u4E3A Logo");
      swLogoSpan.style.cssText = "color:var(--fnos-ui-text);font-weight:500;";
      swLogoRow.appendChild(swLogoSpan);
      swLogoRow.appendChild(swLogo);
      secBodyCarousel.appendChild(swLogoRow);
      swLogo.checked = S.carouselLogoEnabled;
      swLogo.addEventListener("change", () => {
        S.carouselLogoEnabled = swLogo.checked;
        ipcRenderer.invoke("settings:set-carousel-logo", swLogo.checked);
        applyCarouselLogoNow();
      });
      const cats = [
        { id: "appearance", label: "\u5916\u89C2", els: [secAppearance.el] },
        { id: "player", label: "\u64AD\u653E", els: [secSkip.el, secUX.el] },
        // [lc-1102] 三张「弹幕源」卡并列（内置降级源 → 弹弹play → 自建优选源），最后才是屏蔽/样式
        { id: "danmaku", label: "\u5F39\u5E55", els: [secBili.el, secDandan.el, secDmApi.el, secDanmaku.el] },
        { id: "account", label: "\u8D26\u53F7\u540C\u6B65", els: [secBangumi.el, secTmdb.el, secDouban.el, secTrakt.el] },
        { id: "network", label: "\u7F51\u7EDC", els: [secCustomProxy.el, secTmdbDirect.el] },
        { id: "gamepad", label: "\u624B\u67C4", els: [secGamepad.el] },
        { id: "diag", label: "\u8BCA\u65AD\u4E0E\u65E5\u5FD7", els: [secDiag.el, secDebug.el] },
        { id: "about", label: "\u5173\u4E8E", els: [secAbout.el] }
      ];
      const panes = {};
      cats.forEach((cat) => {
        const pane = document.createElement("div");
        pane.style.cssText = "display:none;flex-direction:column;gap:14px;";
        cat.els.forEach((el) => {
          el.style.gridColumn = "";
          pane.appendChild(el);
        });
        pane.dataset.cat = cat.id;
        rightContent.appendChild(pane);
        panes[cat.id] = pane;
      });
      const navBtns = {};
      let _lastCatIdx = 0;
      let searchActive = false;
      const _reduceMotion = () => {
        try {
          return window.matchMedia("(prefers-reduced-motion: reduce)").matches;
        } catch {
          return false;
        }
      };
      const selectCat = (id) => {
        if (searchActive) setSearchMode(false);
        const nextIdx = cats.findIndex((c) => c.id === id);
        const anim = _reduceMotion() ? "" : (nextIdx >= _lastCatIdx ? "fnos-cat-in-r" : "fnos-cat-in-l") + " .22s cubic-bezier(.25,.7,.3,1) both";
        _lastCatIdx = nextIdx;
        for (const c of cats) {
          const on = c.id === id;
          const pane = panes[c.id];
          if (pane) {
            pane.style.display = on ? "flex" : "none";
            pane.style.animation = on ? anim : "none";
            if (on) pane.scrollTop = 0;
          }
          const b = navBtns[c.id];
          if (!b) continue;
          if (on) {
            b.style.background = "var(--fnos-ui-accent)!important";
            b.style.color = "#fff";
            b.style.fontWeight = "700";
            b.style.borderColor = "transparent";
          } else {
            b.style.background = "transparent";
            b.style.color = "var(--fnos-ui-text)";
            b.style.fontWeight = "500";
            b.style.borderColor = "transparent";
          }
        }
      };
      overlay._selectCat = (id) => selectCat(id);
      cats.forEach((cat) => {
        const btn = document.createElement("button");
        btn.type = "button";
        btn.textContent = t(cat.label);
        btn.style.cssText = "text-align:left;padding:10px 12px;border-radius:9px;cursor:pointer;font-size:13px;border:1px solid transparent;background:transparent;color:var(--fnos-ui-text);transition:background .16s ease,color .16s ease;font-weight:500;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;-webkit-app-region:no-drag;app-region:no-drag;";
        btn.onmouseenter = () => {
          if (btn.style.background.indexOf("accent") === -1) btn.style.background = "var(--fnos-ui-row-hover)";
        };
        btn.onmouseleave = () => {
          if (btn.style.background.indexOf("accent") === -1) btn.style.background = "transparent";
        };
        btn.onclick = (e) => {
          e.stopPropagation();
          selectCat(cat.id);
        };
        navBtns[cat.id] = btn;
        leftNav.appendChild(btn);
      });
      selectCat(cats[0].id);
      const searchWrap = document.createElement("div");
      searchWrap.id = "fnos-settings-search";
      searchWrap.style.cssText = "flex-shrink:0;display:flex;align-items:center;gap:7px;margin:0 16px 10px;padding:7px 11px;border-radius:10px;background:var(--fnos-ui-input-bg)!important;box-shadow:inset 0 0 0 1px rgba(255,255,255,.14);transition:box-shadow .15s;-webkit-app-region:no-drag;app-region:no-drag;";
      const searchIcon = document.createElement("span");
      searchIcon.textContent = "\u{1F50D}";
      searchIcon.style.cssText = "font-size:12px;opacity:.7;flex-shrink:0;line-height:1;";
      const searchInput = document.createElement("input");
      searchInput.id = "fnos-settings-search-input";
      searchInput.type = "text";
      searchInput.placeholder = t("\u641C\u7D22\u8BBE\u7F6E\u2026\uFF08Ctrl+F\uFF09");
      searchInput.spellcheck = false;
      searchInput.style.cssText = "flex:1;min-width:0;border:none;outline:none;background:transparent;color:var(--fnos-ui-text);font-size:12.5px;";
      const searchClear = document.createElement("button");
      searchClear.type = "button";
      searchClear.textContent = "\u2715";
      searchClear.style.cssText = "display:none;width:20px;height:20px;flex-shrink:0;border:none;border-radius:50%;cursor:pointer;background:var(--fnos-ui-btn-bg)!important;color:var(--fnos-ui-btn-text2);font-size:10px;line-height:1;transition:background .15s;";
      searchClear.onmouseenter = () => {
        searchClear.style.background = "var(--fnos-ui-btn-hover)!important";
      };
      searchClear.onmouseleave = () => {
        searchClear.style.background = "var(--fnos-ui-btn-bg)!important";
      };
      searchWrap.appendChild(searchIcon);
      searchWrap.appendChild(searchInput);
      searchWrap.appendChild(searchClear);
      searchWrap.addEventListener("click", () => searchInput.focus());
      searchInput.addEventListener("focus", () => {
        searchWrap.style.boxShadow = "inset 0 0 0 1px var(--fnos-ui-accent)";
      });
      searchInput.addEventListener("blur", () => {
        searchWrap.style.boxShadow = "inset 0 0 0 1px rgba(255,255,255,.14)";
      });
      overlay.insertBefore(searchWrap, bodyRow);
      const searchPane = document.createElement("div");
      searchPane.id = "fnos-settings-search-pane";
      searchPane.style.cssText = "display:none;flex-direction:column;gap:6px;";
      rightContent.appendChild(searchPane);
      if (!document.getElementById("fnos-search-hit-style")) {
        const hitSt = document.createElement("style");
        hitSt.id = "fnos-search-hit-style";
        hitSt.textContent = "#fnos-settings-panel .fnos-search-hit{animation:fnos-hit-flash 1.4s ease-out both}@keyframes fnos-hit-flash{0%{box-shadow:inset 0 0 0 999px rgba(76,99,224,.30)}100%{box-shadow:inset 0 0 0 999px rgba(76,99,224,0)}}";
        (document.head || document.documentElement).appendChild(hitSt);
      }
      const norm = (s) => s.replace(/\s+/g, "").toLowerCase();
      const setSearchMode = (on) => {
        if (searchActive === on) return;
        searchActive = on;
        leftNav.style.opacity = on ? ".35" : "1";
        leftNav.style.pointerEvents = on ? "none" : "";
        for (const c of cats) panes[c.id].style.display = "none";
        searchPane.style.display = on ? "flex" : "none";
        if (!on) selectCat(cats[Math.max(_lastCatIdx, 0)].id);
        rightContent.scrollTop = 0;
      };
      const rowsOf = (bodyEl) => {
        const out = [];
        for (const child of Array.from(bodyEl.children)) {
          if (child.dataset.fold === "1") {
            for (const fc of Array.from(child.children)) {
              if (fc.dataset.foldBody === "1") out.push(...Array.from(fc.children));
              else out.push(fc);
            }
            continue;
          }
          out.push(child);
        }
        return out;
      };
      const runSearch = () => {
        const raw = searchInput.value;
        const q = norm(raw);
        searchClear.style.display = q ? "block" : "none";
        if (!q) {
          setSearchMode(false);
          return;
        }
        const hits = [];
        for (const cat of cats) {
          for (const card of cat.els) {
            const bodyEl = Array.from(card.children).find((ch) => ch.dataset && ch.dataset.secBody === "1");
            if (!bodyEl) continue;
            for (const row of rowsOf(bodyEl)) {
              if (getComputedStyle(row).display === "none") continue;
              const label = (row.textContent || "").replace(/\s+/g, " ").trim();
              if (label.length < 2) continue;
              if (norm(label).indexOf(q) !== -1) hits.push({ cat, row, label });
            }
          }
        }
        searchPane.textContent = "";
        if (!hits.length) {
          const empty = document.createElement("div");
          empty.style.cssText = "text-align:center;color:var(--fnos-ui-sub);font-size:12px;padding:26px 0;";
          empty.textContent = "\u672A\u627E\u5230\u4E0E\u300C" + raw.trim() + "\u300D\u5339\u914D\u7684\u8BBE\u7F6E";
          searchPane.appendChild(empty);
        }
        hits.forEach(({ cat, row, label }) => {
          const item = document.createElement("div");
          item.style.cssText = "display:flex;align-items:center;gap:9px;padding:9px 11px;border-radius:10px;cursor:pointer;background:var(--fnos-ui-input-bg)!important;background-image:linear-gradient(165deg,rgba(255,255,255,.05) 0%,rgba(255,255,255,.012) 60%)!important;transition:background .15s;";
          item.onmouseenter = () => {
            item.style.background = "var(--fnos-ui-row-hover)!important";
          };
          item.onmouseleave = () => {
            item.style.background = "var(--fnos-ui-input-bg)!important";
          };
          const badge = document.createElement("span");
          badge.textContent = t(cat.label);
          badge.style.cssText = "flex-shrink:0;font-size:10px;font-weight:700;color:#fff;padding:3px 8px;border-radius:6px;background:var(--fnos-ui-accent)!important;letter-spacing:.3px;";
          const txt = document.createElement("span");
          txt.textContent = label.length > 52 ? label.slice(0, 52) + "\u2026" : label;
          txt.title = label;
          txt.style.cssText = "flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;color:var(--fnos-ui-text);";
          const arrow = document.createElement("span");
          arrow.textContent = "\u25B8";
          arrow.style.cssText = "flex-shrink:0;color:var(--fnos-ui-sub);font-size:11px;";
          item.appendChild(badge);
          item.appendChild(txt);
          item.appendChild(arrow);
          item.addEventListener("click", () => {
            searchInput.value = "";
            searchClear.style.display = "none";
            setSearchMode(false);
            selectCat(cat.id);
            const foldHost = row.closest("[data-fold]");
            if (foldHost && typeof foldHost.__setOpen === "function") foldHost.__setOpen(true);
            requestAnimationFrame(() => {
              row.scrollIntoView({ behavior: "smooth", block: "center" });
              row.classList.remove("fnos-search-hit");
              void row.offsetWidth;
              row.classList.add("fnos-search-hit");
              setTimeout(() => row.classList.remove("fnos-search-hit"), 1500);
            });
          });
          searchPane.appendChild(item);
        });
        setSearchMode(true);
      };
      let searchTimer;
      searchInput.addEventListener("input", () => {
        window.clearTimeout(searchTimer);
        searchTimer = window.setTimeout(runSearch, 90);
      });
      searchInput.addEventListener("keydown", (e) => {
        if (e.key === "Escape") {
          if (searchInput.value) {
            e.stopPropagation();
            searchInput.value = "";
            searchClear.style.display = "none";
            setSearchMode(false);
          }
        } else if (e.key === "Enter") {
          e.preventDefault();
        }
      });
      searchClear.addEventListener("click", (e) => {
        e.stopPropagation();
        searchInput.value = "";
        searchClear.style.display = "none";
        setSearchMode(false);
        searchInput.focus();
      });
      document.addEventListener("keydown", (e) => {
        if ((e.ctrlKey || e.metaKey) && (e.key === "f" || e.key === "F") && overlay.style.display === "flex") {
          e.preventDefault();
          e.stopPropagation();
          searchInput.focus();
          searchInput.select();
        }
      });
      resetSettingsSearch = () => {
        if (!searchActive && !searchInput.value) return;
        searchInput.value = "";
        searchClear.style.display = "none";
        if (searchActive) setSearchMode(false);
      };
      const refreshDouban = async () => {
        try {
          const st = await ipcRenderer.invoke("douban:login-status");
          if (st && st.loggedIn) {
            doubanStatus.textContent = t("\u5DF2\u767B\u5F55\u8C46\u74E3 \u2713");
            doubanStatus.style.color = "var(--fnos-ui-ok)";
          } else {
            doubanStatus.textContent = t('\u672A\u767B\u5F55\u8C46\u74E3\uFF08\u70B9"\u626B\u7801\u767B\u5F55"\uFF09');
            doubanStatus.style.color = "var(--fnos-ui-warn)";
          }
          swDouban.checked = !!(st && st.enabled);
        } catch {
          doubanStatus.textContent = t("\u72B6\u6001\u83B7\u53D6\u5931\u8D25");
          doubanStatus.style.color = "var(--fnos-ui-warn)";
        }
      };
      ipcRenderer.on("douban:login-changed", () => {
        refreshDouban();
      });
      const refreshBili = async () => {
        try {
          const st = await ipcRenderer.invoke("bili:cookie-status");
          if (st && st.exists) {
            biliStatus.textContent = t("\u5DF2\u767B\u5F55 \u2713");
            biliStatus.style.color = "var(--fnos-ui-ok)";
          } else {
            biliStatus.textContent = t("\u672A\u767B\u5F55");
            biliStatus.style.color = "var(--fnos-ui-warn)";
          }
        } catch {
          biliStatus.textContent = t("\u72B6\u6001\u83B7\u53D6\u5931\u8D25");
          biliStatus.style.color = "var(--fnos-ui-warn)";
        }
      };
      let _biliQrTimer = 0;
      let _biliLibReady = false;
      const ensureBiliQrLib = async () => {
        if (_biliLibReady && window.qrcode) return true;
        try {
          const src = await ipcRenderer.invoke("bili:qr-lib");
          if (!src) return false;
          const s = document.createElement("script");
          s.textContent = src;
          document.head.appendChild(s);
          _biliLibReady = !!window.qrcode;
          return _biliLibReady;
        } catch {
          return false;
        }
      };
      const openBiliLogin = async () => {
        let modal = document.getElementById("fnos-bili-modal");
        if (!modal) {
          modal = document.createElement("div");
          modal.id = "fnos-bili-modal";
          modal.style.cssText = "position:fixed;z-index:2147483700;display:none;align-items:center;justify-content:center;left:0;top:0;width:100%;height:100%;background:var(--fnos-modal-overlay);";
          modal.setAttribute("data-fnos-ui", "1");
          const box = document.createElement("div");
          box.style.cssText = "width:300px;padding:22px 20px 18px;border-radius:18px;text-align:center;color:var(--fnos-ui-text);background:var(--fnos-ui-panel-bg)!important;backdrop-filter:blur(30px) saturate(150%);-webkit-backdrop-filter:blur(30px) saturate(150%);box-shadow:0 18px 50px rgba(80,60,120,.3),var(--fnos-modal-inner-shadow);border:1px solid var(--fnos-ui-border-outer);";
          box.innerHTML = '<div style="font-size:15px;font-weight:700;margin-bottom:4px;">B\u7AD9\u5F39\u5E55\u767B\u5F55</div><div style="font-size:11px;color:var(--fnos-ui-sec);margin-bottom:14px;">\u8BF7\u7528 B\u7AD9 APP \u626B\u7801\u767B\u5F55</div><div class="fnos-bili-qr" style="width:200px;height:200px;margin:0 auto 12px;display:flex;align-items:center;justify-content:center;background:var(--fnos-qr-bg);border-radius:12px;padding:10px;box-sizing:border-box;overflow:hidden;"></div><div class="fnos-bili-tip" style="font-size:12px;color:var(--fnos-ui-muted);min-height:18px;margin-bottom:14px;">\u51C6\u5907\u4E2D\u2026</div>';
          const closeB = document.createElement("button");
          closeB.type = "button";
          closeB.textContent = t("\u53D6\u6D88");
          closeB.style.cssText = "width:100%;padding:9px;border-radius:10px;cursor:pointer;font-size:12px;font-weight:600;background:var(--fnos-ui-btn-bg)!important;color:var(--fnos-ui-btn-text2);border:1px solid var(--fnos-ui-border-strong);";
          box.appendChild(closeB);
          modal.appendChild(box);
          modal.addEventListener("click", (e) => {
            if (e.target === modal) {
              modal.style.display = "none";
              clearInterval(_biliQrTimer);
            }
          });
          closeB.addEventListener("click", (e) => {
            e.stopPropagation();
            modal.style.display = "none";
            clearInterval(_biliQrTimer);
          });
          document.body.appendChild(modal);
        }
        const m = modal;
        m.style.display = "flex";
        const qrWrap = m.querySelector(".fnos-bili-qr");
        const tip = m.querySelector(".fnos-bili-tip");
        if (qrWrap) qrWrap.innerHTML = "\u751F\u6210\u4E8C\u7EF4\u7801\u4E2D\u2026";
        if (tip) tip.textContent = "";
        clearInterval(_biliQrTimer);
        const okLib = await ensureBiliQrLib();
        if (!okLib) {
          if (qrWrap) qrWrap.textContent = t("\u4E8C\u7EF4\u7801\u5E93\u52A0\u8F7D\u5931\u8D25");
          return;
        }
        const gen = await ipcRenderer.invoke("bili:qr-generate");
        if (!gen || !gen.ok) {
          if (qrWrap) qrWrap.textContent = "\u83B7\u53D6\u5931\u8D25: " + (gen && gen.error || "\u672A\u77E5");
          return;
        }
        try {
          const qr = window.qrcode(0, "M");
          qr.addData(gen.url);
          qr.make();
          if (qrWrap) {
            qrWrap.innerHTML = qr.createSvgTag(6, 10);
            const svg = qrWrap.querySelector("svg");
            if (svg) {
              svg.style.width = "100%";
              svg.style.height = "100%";
            }
          }
        } catch (e) {
          if (qrWrap) qrWrap.textContent = "\u6E32\u67D3\u5931\u8D25: " + ((e == null ? void 0 : e.message) || e);
        }
        if (tip) tip.textContent = t("\u8BF7\u7528 B\u7AD9 APP \u626B\u7801");
        _biliQrTimer = window.setInterval(async () => {
          const r = await ipcRenderer.invoke("bili:qr-poll", gen.key);
          if (r.code === 0) {
            clearInterval(_biliQrTimer);
            if (tip) tip.textContent = t("\u767B\u5F55\u6210\u529F\uFF01");
            refreshBili();
            window.setTimeout(() => {
              m.style.display = "none";
            }, 900);
          } else if (r.expired) {
            clearInterval(_biliQrTimer);
            if (tip) tip.textContent = t("\u4E8C\u7EF4\u7801\u5DF2\u8FC7\u671F\uFF0C\u8BF7\u91CD\u65B0\u70B9\u51FB\u626B\u7801\u767B\u5F55");
            if (qrWrap) qrWrap.innerHTML = "\u4E8C\u7EF4\u7801\u5DF2\u5931\u6548";
          } else {
            if (tip) tip.textContent = r.status || "\u7B49\u5F85\u626B\u7801\u2026";
          }
        }, 1500);
      };
      scanBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        openBiliLogin();
      });
      logoutBiliBtn.addEventListener("click", async (e) => {
        e.stopPropagation();
        try {
          const r = await ipcRenderer.invoke("bili:clear");
          biliStatus.textContent = r && r.ok ? "\u5DF2\u6E05\u9664\u767B\u5F55\u4FE1\u606F" : "\u6E05\u9664\u5931\u8D25";
          biliStatus.style.color = "var(--fnos-ui-warn)";
        } catch {
          biliStatus.textContent = t("\u6E05\u9664\u5931\u8D25");
        }
      });
      saveBiliCookieBtn.addEventListener("click", async (e) => {
        e.stopPropagation();
        const r = await ipcRenderer.invoke("bili:manual-cookie", biliManualTa.value);
        if (r && r.ok) {
          biliManualTa.value = "";
          refreshBili();
        } else biliStatus.textContent = "\u4FDD\u5B58\u5931\u8D25\uFF1A" + (r && (r.msg || r.error) || "\u672A\u77E5");
      });
      const refreshExit = () => {
        const cur = overlay._exitMode || "ask";
        exitEls.forEach((b) => {
          const on = b.dataset.mode === cur;
          b.style.background = (on ? "var(--fnos-ui-exit-on)" : "var(--fnos-ui-exit-off)") + "!important";
          b.style.color = on ? "#fff" : "var(--fnos-ui-muted)";
          b.style.fontWeight = on ? "700" : "500";
          b.style.border = (on ? "var(--fnos-exit-border-on)" : "var(--fnos-exit-border-off)") + "!important";
        });
      };
      exitEls.forEach((b) => {
        b.onmouseenter = () => {
          if (b.dataset.mode !== (overlay._exitMode || "ask")) b.style.background = "var(--fnos-ui-btn-hover2)!important";
        };
        b.onmouseleave = () => {
          refreshExit();
        };
      });
      const footer = document.createElement("div");
      footer.style.cssText = "height:6px;flex-shrink:0;";
      overlay.appendChild(footer);
      overlay._refresh = async () => {
        let s = null;
        try {
          s = await ipcRenderer.invoke("settings:get");
        } catch (err) {
          log("SETTINGS refresh failed: settings:get invoke error", err);
          return;
        }
        if (!s || typeof s !== "object") {
          log("SETTINGS refresh failed: settings:get returned", s);
          return;
        }
        const seg2 = (name, fn) => {
          try {
            fn();
          } catch (err) {
            log(`SETTINGS refresh segment [${name}] failed`, err);
          }
        };
        seg2("switches", () => {
          const dl = !!(s.downloadProxy && s.downloadProxy.enabled);
          swProxy.checked = dl;
          swHide.checked = !!s.hideOriginalPlayButton;
          swNas.checked = !!s.nasProxyEnabled;
          S.detailBoxless = !!s.detailBoxless;
          if (_beautifyToggle) {
            _beautifyToggle.checked = !S.detailBoxless;
            if (_beautifyPaint) _beautifyPaint();
          }
          swWheel.checked = !!s.wheelHScroll;
          S.wheelHScrollEnabled = !!s.wheelHScroll;
          swLogo.checked = !!s.carouselLogoEnabled;
          S.carouselLogoEnabled = !!s.carouselLogoEnabled;
          log("[\u5F00\u5173\u56DE\u586B] swProxy=" + swProxy.checked + " swHide=" + swHide.checked + " swNas=" + swNas.checked + " \u7F8E\u5316=" + (!!_beautifyToggle && _beautifyToggle.checked) + " swWheel=" + swWheel.checked + " swLogo=" + swLogo.checked);
        });
        seg2("players", () => {
          mpvPath.textContent = s.mpvPath || "\u5E94\u7528\u5185\u7F6E\uFF08\u5DF2\u968F\u5B89\u88C5\u5305\u5206\u53D1\uFF0C\u65E0\u9700\u672C\u673A\u5B89\u88C5\uFF09";
          potPathEl.textContent = s.potPath || "\u5E94\u7528\u5185\u7F6E\uFF08\u5DF2\u968F\u5B89\u88C5\u5305\u5206\u53D1\uFF0C\u65E0\u9700\u672C\u673A\u5B89\u88C5\uFF09";
          shaderSel.value = s.mpvDefaultShader || "off";
          renderIccBtn(s.mpvIccEnabled !== false);
          overlay._defaultPlayer = s.defaultPlayer || "mpv";
          refreshDefaultPlayer();
          overlay._exitMode = s.exitMode || "ask";
          refreshExit();
        });
        seg2("accounts", () => {
          refreshBili();
          refreshDouban();
        });
        seg2("debug", () => {
          swDebug.checked = !!s.debugEnabled;
          const dc = s.debugComponents || {};
          debugComps.forEach(([k]) => {
            if (swDebugComps[k]) swDebugComps[k].checked = dc[k] !== false;
          });
        });
        seg2("bangumi", () => {
          const bt = s.bangumiToken || null;
          if (bt) {
            bangumiReal = bt;
            bangumiInput.value = maskBangumi(bt);
            bangumiInput.readOnly = true;
            bangumiStatus.textContent = t("\u5DF2\u4FDD\u5B58 Token");
            bangumiStatus.style.color = "var(--fnos-ui-ok)";
          } else {
            bangumiReal = "";
            bangumiInput.value = "";
            bangumiInput.readOnly = false;
            bangumiStatus.textContent = "";
          }
          swBangumiSync.checked = !!s.bangumiSyncEnabled;
          bangumiThresholdInput.value = String(s.bangumiSyncThreshold || 80);
        });
        seg2("tmdb", () => {
          const kt = s.tmdbApiKey || null;
          if (kt) {
            tmdbReal = kt;
            tmdbInput.value = maskTmdb(kt);
            tmdbInput.readOnly = true;
            tmdbStatus.textContent = t("\u5DF2\u4FDD\u5B58 TMDB Key");
            tmdbStatus.style.color = "var(--fnos-ui-ok)";
          } else {
            tmdbReal = "";
            tmdbInput.value = "";
            tmdbInput.readOnly = false;
            tmdbStatus.textContent = "";
          }
          dcToggle.checked = !!s.tmdbDirectConnect;
          const dip = s.tmdbDirectIp || null;
          dcApiInput.value = dip && dip.api || "";
          dcImgInput.value = dip && dip.img || "";
        });
        seg2("bili-search", () => {
          swMpvBiliSearch.checked = s.mpvBiliSearchEnabled !== false;
          aggInput.value = String(s.mpvBiliAggregateThreshold == null ? 1500 : s.mpvBiliAggregateThreshold < 0 ? 0 : s.mpvBiliAggregateThreshold);
        });
        seg2("danmaku", () => {
          const bt = Array.isArray(s.biliDanmakuBlockTypes) ? s.biliDanmakuBlockTypes : [];
          for (const b of blockToggles) b.input.checked = bt.includes(b.key);
          if (danBlacklist && danBlacklist.ta) danBlacklist.ta.value = s.biliDanmakuBlacklist || "";
          ddRealId = s.dandanplayAppId || "";
          ddRealSecret = s.dandanplayAppSecret || "";
          ddIdInput.value = ddRealId ? maskDd(ddRealId) : "";
          ddIdInput.readOnly = !!ddRealId;
          ddSecretInput.value = ddRealSecret ? maskDd(ddRealSecret) : "";
          ddSecretInput.readOnly = !!ddRealSecret;
          if (ddRealId) ddStatus.textContent = t("\u5DF2\u4FDD\u5B58\u81EA\u5B9A\u4E49\u51ED\u8BC1\uFF0C\u4E0B\u6B21 MPV \u64AD\u653E\u65F6\u751F\u6548\u3002");
          ddSetState(!!ddRealId);
          swDanmuApi.checked = s.danmuApiEnabled === true;
          dmApiInput.value = s.danmuApiBase || "";
          if (swDanmuApi.checked) {
            dmApiStatus.textContent = dmApiInput.value ? t("\u5DF2\u542F\u7528\u81EA\u5EFA\u5F39\u5E55\u63A5\u53E3\u4F5C\u4E3A\u4F18\u9009\u6E90\uFF0C\u672A\u547D\u4E2D\u65F6\u81EA\u52A8\u964D\u7EA7\u5230 B\u7AD9\u3002") : t("\u5DF2\u5F00\u542F\u4F46\u672A\u586B\u670D\u52A1\u5730\u5740 \u2014\u2014 \u5C55\u5F00\u300C\u670D\u52A1\u5730\u5740\u4E0E\u8FDE\u901A\u6D4B\u8BD5\u300D\u586B\u5199\u540E\u70B9\u4FDD\u5B58\u3002");
            dmApiStatus.style.color = dmApiInput.value ? "var(--fnos-ui-sub)" : "var(--fnos-ui-warn)";
          }
        });
        log("SETTINGS refresh done: bangumiSyncEnabled=" + String(s.bangumiSyncEnabled) + " swChecked=" + String(swBangumiSync.checked) + " token=" + (s.bangumiToken ? "set" : "none"));
      };
      document.addEventListener("click", (ev) => {
        if (overlay.style.display !== "flex") return;
        const t2 = ev.target;
        if (overlay.contains(t2)) return;
        const sb = document.getElementById("fnos-settings-btn");
        if (sb && sb.contains(t2)) return;
        if (t2 instanceof Element) {
          const withinOtherUi = t2.closest("#fnos-dialog-overlay") || t2.closest("#fnos-feedback-modal") || t2.closest("#fnos-qq-group-modal") || t2.closest("#fnos-bili-modal") || t2.closest("#fnos-history-overlay") || t2.closest("#fntv-patch-apply-popup") || t2.closest("#fntv-test-wizard") || t2.closest("#fntv-version-switch-modal") || t2.closest("#fntv-unlock-modal");
          if (withinOtherUi) return;
        }
        overlay.style.display = "none";
      }, true);
      document.body.appendChild(mask);
      document.body.appendChild(overlay);
    }
    function openSettingsPanel(_panel, sectionId) {
      const overlay = document.getElementById("fnos-settings-panel");
      if (!overlay) return;
      overlay.style.top = "50%";
      overlay.style.left = "50%";
      overlay.style.right = "auto";
      overlay.style.bottom = "auto";
      overlay.style.transform = "translate(-50%, -50%)";
      overlay.style.width = "min(680px, calc(100vw - 80px))";
      overlay.style.height = Math.min(820, window.innerHeight - 100) + "px";
      overlay.style.maxHeight = window.innerHeight - 100 + "px";
      overlay.style.display = "flex";
      const mask = document.getElementById("fnos-settings-mask");
      if (mask) mask.style.display = "block";
      const refresh = overlay._refresh;
      if (typeof refresh === "function") refresh();
      if (sectionId) {
        const catMap = { danmaku: "danmaku" };
        const sel = overlay._selectCat;
        if (catMap[sectionId] && typeof sel === "function") {
          sel(catMap[sectionId]);
          if (sectionId === "danmaku") {
            const ex = overlay._expandDanmakuFold;
            if (typeof ex === "function") ex();
          }
        } else {
          const target = document.getElementById("sec-" + sectionId);
          if (target) requestAnimationFrame(() => target.scrollIntoView({ behavior: "smooth", block: "start" }));
        }
      }
    }
    ipcRenderer.on("fntv-open-settings", (_e, sectionId) => {
      if (sectionId === "patch") {
        openSettingsPanel(void 0, "patch");
        setTimeout(() => {
          console.log("[EmbyWall][patch] \u66F4\u65B0\u5F39\u7A97\u8DF3\u8F6C\u8BBE\u7F6E\u9762\u677F\u540E\u81EA\u52A8\u5E94\u7528\u8865\u4E01");
          fntvOpenPatchApplyPopup(true);
        }, 350);
        return;
      }
      openSettingsPanel(void 0, sectionId);
    });
    function isOpaqueLightBg(bg) {
      if (!bg) return false;
      const m = bg.match(/rgba?\(([^)]+)\)/);
      if (!m) return false;
      const parts = m[1].split(",").map((s) => parseFloat(s.trim()));
      const [r, g, b, a = 1] = parts;
      if (a < 0.05) return false;
      return r >= 235 && g >= 235 && b >= 235;
    }
    const animateCloseDrawer = (d) => {
      d.classList.remove("drawer-open");
      window.setTimeout(() => {
        if (!d.classList.contains("drawer-open")) d.style.removeProperty("display");
      }, 340);
    };
    const applyTopNavTransparent = () => {
      const burger = document.querySelector('[class*="lg:!hidden"]:not([class*="inset-0"])');
      if (!burger) return;
      let el = burger.parentElement;
      for (let i = 0; i < 4 && el; i++) {
        const bg = getComputedStyle(el).backgroundColor;
        const m = bg.match(/rgba?\(([^)]+)\)/);
        if (m) {
          const parts = m[1].split(",").map((s) => parseFloat(s.trim()));
          const a = parts.length >= 4 ? parts[3] : 1;
          if (a > 0) {
            el.style.setProperty("background", "transparent", "important");
            el.style.setProperty("background-color", "transparent", "important");
            el.style.setProperty("backdrop-filter", "none", "important");
            el.style.setProperty("-webkit-backdrop-filter", "none", "important");
            log("[lc-875] top-nav transparentized:", (el.className || el.tagName).slice(0, 60));
            break;
          }
        }
        el = el.parentElement;
      }
    };
    const ensureBurgerVisible = () => {
      const burger = document.querySelector('[class*="lg:!hidden"]:not([class*="inset-0"])');
      if (!burger) return;
      if (getComputedStyle(burger).display === "none") {
        burger.style.setProperty("display", "flex", "important");
      }
      const _dr = document.querySelector('.fixed.inset-0[class*="lg:!hidden"]');
      if (_dr) applySidebarGlass(_dr);
      if (!burger.dataset.burgerHooked) {
        burger.dataset.burgerHooked = "1";
        burger.addEventListener("click", (e) => {
          if (e.target.closest("a")) return;
          e.preventDefault();
          e.stopImmediatePropagation();
          const drawer2 = document.querySelector('.fixed.inset-0[class*="lg:!hidden"]');
          if (!drawer2) return;
          if (drawer2.classList.contains("drawer-open")) {
            animateCloseDrawer(drawer2);
            log("BURGER -> CLOSE (anim)");
          } else {
            openDrawer(drawer2);
            log("BURGER -> OPEN (anim)");
          }
        }, true);
        log("BURGER click-hook installed (capture+stop)");
      }
      const drawer = document.querySelector('.fixed.inset-0[class*="lg:!hidden"]');
      if (drawer && !drawer.dataset.maskHooked) {
        drawer.dataset.maskHooked = "1";
        drawer.addEventListener("click", (e) => {
          const panel = drawer.querySelector('[class*="relative"]');
          const onPanel = panel ? panel.contains(e.target) : false;
          if (onPanel) return;
          const backdrop = drawer.querySelector(".absolute.inset-0") || drawer.querySelector('[class*="absolute"]');
          const onBackdrop = backdrop && backdrop.contains(e.target) || e.target === drawer;
          if (!onBackdrop) return;
          e.stopImmediatePropagation();
          if (drawer.classList.contains("drawer-open")) {
            animateCloseDrawer(drawer);
            log("MASK -> CLOSED (anim)");
          }
        }, true);
        log("MASK click-close-hook installed (capture+stop)");
      }
      applyTopNavTransparent();
      scheduleTopLeftIconContrast(500);
    };
    const _TL_SIDEBAR_SEL = 'aside, [class*="sidebar"], [class*="drawer"], [class*="offcanvas"], [id*="sidebar"], [id*="drawer"]';
    const _TL_DARK_THRESHOLD = 140;
    let _tlTimer = 0;
    let _tlBusy = false;
    let _tlLastApply = 0;
    let _tlLum = null;
    let _tlLumTs = 0;
    const _tlImgCache = /* @__PURE__ */ new Map();
    function collectTopLeftIcons() {
      const out = [];
      const push2 = (el) => {
        const h = el;
        if (!h || out.indexOf(h) >= 0) return;
        const r = h.getBoundingClientRect();
        if (r.width < 6 || r.height < 6 || r.height > 64) return;
        if (r.top > 160 || r.left > 360) return;
        if (h.closest(_TL_SIDEBAR_SEL)) return;
        if (getComputedStyle(h).visibility === "hidden") return;
        out.push(h);
      };
      push2(document.querySelector('button[aria-label="\u8FD4\u56DE"]'));
      push2(document.querySelector('[class*="lg:!hidden"]:not([class*="inset-0"])'));
      push2(document.getElementById("fnos-refresh-btn"));
      const burger = document.querySelector('[class*="lg:!hidden"]:not([class*="inset-0"])');
      const navBar = burger ? burger.parentElement : null;
      if (navBar) {
        const items = navBar.querySelectorAll("a, span, p");
        for (let i = 0; i < items.length && i < 60; i++) {
          const it = items[i];
          if (it.children.length > 0) continue;
          if (!(it.textContent || "").trim()) continue;
          push2(it);
        }
      }
      return out;
    }
    function _lumOf(r, g, b) {
      return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }
    function imageTopLeftLuminance(url) {
      const cached = _tlImgCache.get(url);
      if (cached !== void 0) return Promise.resolve(cached);
      return new Promise((resolve) => {
        let done = false;
        const finish = (v) => {
          if (done) return;
          done = true;
          _tlImgCache.set(url, v);
          if (_tlImgCache.size > 64) _tlImgCache.clear();
          resolve(v);
        };
        window.setTimeout(() => finish(null), 4500);
        let im;
        try {
          im = new Image();
          im.crossOrigin = "anonymous";
        } catch (_) {
          finish(null);
          return;
        }
        im.onload = () => {
          try {
            const W = 24, H = 24;
            const c = document.createElement("canvas");
            c.width = W;
            c.height = H;
            const ctx = c.getContext("2d");
            if (!ctx) {
              finish(null);
              return;
            }
            const sw = Math.max(1, Math.floor((im.naturalWidth || 1) * 0.45));
            const sh = Math.max(1, Math.floor((im.naturalHeight || 1) * 0.45));
            ctx.drawImage(im, 0, 0, sw, sh, 0, 0, W, H);
            const d = ctx.getImageData(0, 0, W, H).data;
            let sum = 0, n = 0;
            for (let i = 0; i < d.length; i += 4) {
              if (d[i + 3] < 16) continue;
              sum += _lumOf(d[i], d[i + 1], d[i + 2]);
              n++;
            }
            finish(n ? sum / n : null);
          } catch (_) {
            finish(null);
          }
        };
        im.onerror = () => finish(null);
        im.src = url;
      });
    }
    async function detectBehindLuminance(icon) {
      const r = icon.getBoundingClientRect();
      const x = Math.min(Math.max(r.left + r.width / 2, 2), window.innerWidth - 2);
      const y = Math.min(Math.max(r.top + r.height / 2, 2), window.innerHeight - 2);
      const anyDoc = document;
      if (typeof anyDoc.elementsFromPoint !== "function") return null;
      let stack;
      try {
        stack = Array.from(anyDoc.elementsFromPoint(x, y)).filter(Boolean);
      } catch (_) {
        return null;
      }
      const overlays = [];
      const blend = (base2) => {
        let L = base2;
        for (let i = overlays.length - 1; i >= 0; i--) L = L * (1 - overlays[i].a) + overlays[i].l * overlays[i].a;
        return L;
      };
      for (const el of stack) {
        if (el === icon || icon.contains(el)) continue;
        let cs;
        try {
          cs = getComputedStyle(el);
        } catch (_) {
          continue;
        }
        const m = (cs.backgroundColor || "").match(/rgba?\(([^)]+)\)/);
        if (m) {
          const p = m[1].split(",").map((s) => parseFloat(s.trim()));
          const a = p.length >= 4 ? p[3] : 1;
          if (!isNaN(p[0]) && !isNaN(p[1]) && !isNaN(p[2])) {
            if (a >= 0.5) return blend(_lumOf(p[0], p[1], p[2]));
            if (a >= 0.05) overlays.push({ l: _lumOf(p[0], p[1], p[2]), a });
          }
        }
        const bi = cs.backgroundImage || "";
        if (bi && bi !== "none") {
          const u = bi.match(/url\(["']?([^"')]+)["']?\)/);
          if (u && u[1]) {
            const l = await imageTopLeftLuminance(u[1]);
            if (l != null) return blend(l);
          }
        }
        if (el.tagName === "IMG") {
          const src = el.currentSrc || el.src || "";
          if (src) {
            const l = await imageTopLeftLuminance(src);
            if (l != null) return blend(l);
          }
        }
      }
      return null;
    }
    function paintTopLeftIcons(icons, lum) {
      const dark = lum < _TL_DARK_THRESHOLD;
      const color = dark ? "rgba(255,255,255,.96)" : "rgba(22,18,32,.92)";
      const shadow = dark ? "drop-shadow(0 1px 3px rgba(0,0,0,.65)) drop-shadow(0 0 2px rgba(0,0,0,.45))" : "drop-shadow(0 1px 2px rgba(255,255,255,.85))";
      for (const ic of icons) {
        ic.style.setProperty("color", color, "important");
        ic.style.setProperty("-webkit-text-fill-color", color, "important");
        ic.style.setProperty("filter", shadow, "important");
        ic.dataset.fntvTlIcon = dark ? "light" : "dark";
        const svgs = ic.tagName.toLowerCase() === "svg" ? [ic] : Array.from(ic.querySelectorAll("svg"));
        for (const sv of svgs) {
          sv.style.setProperty("color", color, "important");
          const targets = [sv].concat(Array.from(sv.querySelectorAll("*")));
          for (const t2 of targets) {
            const attrs = ["fill", "stroke"];
            for (const attr of attrs) {
              const v = t2.getAttribute(attr);
              if (v && v !== "none" && !/^currentcolor$/i.test(v) && !/^url\(/i.test(v)) {
                t2.setAttribute(attr, "currentColor");
              }
            }
          }
        }
      }
    }
    async function applyTopLeftIconContrast() {
      if (_tlBusy) return;
      _tlBusy = true;
      try {
        const icons = collectTopLeftIcons();
        if (!icons.length) return;
        const need = icons.some((i) => !i.dataset.fntvTlIcon);
        const now = Date.now();
        if (!need && now - _tlLastApply < 1500) return;
        if (document.body.classList.contains("fnos-beautify")) {
          paintTopLeftIcons(icons, 0);
          _tlLastApply = Date.now();
          return;
        }
        let lum = _tlLum != null && now - _tlLumTs < 8e3 ? _tlLum : null;
        if (lum == null) {
          for (const ic of icons) {
            lum = await detectBehindLuminance(ic);
            if (lum != null) break;
          }
          if (lum == null) lum = isDetailPage() ? 60 : 235;
          _tlLum = lum;
          _tlLumTs = now;
        }
        paintTopLeftIcons(icons, lum);
        _tlLastApply = Date.now();
      } catch (e) {
        log("[lc-925] \u5DE6\u4E0A\u89D2\u53CD\u8272\u5F02\u5E38: " + String(e).substring(0, 80));
      } finally {
        _tlBusy = false;
      }
    }
    function scheduleTopLeftIconContrast(delay = 400) {
      window.clearTimeout(_tlTimer);
      _tlTimer = window.setTimeout(() => {
        void applyTopLeftIconContrast();
      }, delay);
    }
    function resetTopLeftIconContrast() {
      _tlLum = null;
      _tlLumTs = 0;
      _tlLastApply = 0;
    }
    const _scheduleTopLeftAfterNav = () => {
      resetTopLeftIconContrast();
      scheduleTopLeftIconContrast(700);
      [1600, 3200].forEach((ms) => window.setTimeout(() => {
        void applyTopLeftIconContrast();
      }, ms));
    };
    window.fntvTopLeftIconDiag = function() {
      const icons = collectTopLeftIcons();
      const info = {
        url: location.href,
        cachedLum: _tlLum,
        count: icons.length,
        icons: icons.map((i) => ({
          tag: i.tagName,
          id: i.id || "",
          cls: (i.className || "").toString().slice(0, 50),
          text: (i.textContent || "").trim().slice(0, 12),
          mode: i.dataset.fntvTlIcon || "(\u672A\u5904\u7406)",
          color: i.style.color || "",
          rect: `${Math.round(i.getBoundingClientRect().left)},${Math.round(i.getBoundingClientRect().top)}`
        }))
      };
      console.log("[fntvTopLeftIconDiag]", JSON.stringify(info, null, 2));
      log("[fntvTopLeftIconDiag] " + JSON.stringify(info));
      return info;
    };
    ensureBurgerVisible();
    [800, 2e3, 4e3].forEach((t2) => setTimeout(ensureBurgerVisible, t2));
    scheduleTopLeftIconContrast(700);
    [1500, 3500, 7e3].forEach((t2) => window.setTimeout(() => {
      void applyTopLeftIconContrast();
    }, t2));
    let _tlScrollTimer = 0;
    const _tlOnScrollOrResize = () => {
      window.clearTimeout(_tlScrollTimer);
      _tlScrollTimer = window.setTimeout(() => {
        resetTopLeftIconContrast();
        void applyTopLeftIconContrast();
      }, 500);
    };
    window.addEventListener("scroll", _tlOnScrollOrResize, { passive: true });
    window.addEventListener("resize", _tlOnScrollOrResize, { passive: true });
    window.fntvCloseSidebar = function() {
      const drawer = document.querySelector('.fixed.inset-0[class*="lg:!hidden"]');
      if (drawer && drawer.classList.contains("drawer-open")) animateCloseDrawer(drawer);
    };
    window.fntvDumpSeasonDOM = function() {
      var _a;
      const info = {
        cardRoot: document.querySelectorAll(".card-root").length,
        details: document.querySelectorAll('[data-id="details"]').length,
        msContainer: document.querySelectorAll(".ms-container").length,
        bodyClass: document.body.className,
        has2col: !!document.querySelector(".fnos-season-2col"),
        url: location.href,
        strongs: Array.from(document.querySelectorAll("strong,h2,h3,h4")).map((s) => (s.textContent || "").trim()).filter(Boolean).slice(0, 30)
      };
      const first = document.querySelector('.card-root, [data-id="details"]');
      if (first) {
        info.firstCardClass = first.className;
        const chain = [];
        let p = first.parentElement;
        for (let i = 0; i < 6 && p; i++) {
          const r = p.getBoundingClientRect();
          chain.push(`${(p.className || p.tagName).toString().substring(0, 50)} | w=${Math.round(r.width)} | ${(p.classList.contains("relative") ? "relative " : "") + (p.classList.contains("w-full") ? "w-full" : "")}`);
          p = p.parentElement;
        }
        info.firstCardParentChain = chain;
      }
      const cand = [];
      for (const s of Array.from(document.querySelectorAll("strong,h2,h3,h4,.semi-typography-heading"))) {
        const t2 = (s.textContent || "").trim();
        if (/选集|剧集|分集|Episodes|episodes/i.test(t2)) {
          const sb = s.nextElementSibling;
          cand.push(`\u6807\u9898"${t2}" next=${sb ? (sb.className || sb.tagName).toString().substring(0, 40) : "null"} parent=${(((_a = s.parentElement) == null ? void 0 : _a.className) || "").toString().substring(0, 40)}`);
        }
      }
      info.seasonTitleCandidates = cand;
      console.log("[fntvDumpSeasonDOM]", JSON.stringify(info, null, 2));
      log("[fntvDumpSeasonDOM] " + JSON.stringify(info));
      return info;
    };
    const injectRefreshButton = () => {
      var _a, _b;
      if (document.getElementById("fnos-refresh-btn")) return;
      const burger = document.querySelector('[class*="lg:!hidden"]:not([class*="inset-0"])');
      if (!burger) return;
      const SIDEBAR_SEL = 'aside, [class*="sidebar"], [class*="drawer"], [class*="offcanvas"], [class*="side-panel"], [role="dialog"][aria-label*="\u5BFC\u822A"], [id*="sidebar"], [id*="drawer"]';
      if (burger.closest(SIDEBAR_SEL)) return;
      const navBar = burger.parentElement;
      if (!navBar) return;
      let anchorEl = null;
      let sibling = burger.nextElementSibling;
      while (sibling) {
        if ((sibling.textContent || "").trim() === "\u9996\u9875" || sibling.querySelector(":scope > *")) {
          const textEls = sibling.querySelectorAll("*");
          for (const t2 of Array.from(textEls)) {
            if (t2.children.length === 0 && (t2.textContent || "").trim() === "\u9996\u9875") {
              anchorEl = (_a = t2.parentElement) != null ? _a : sibling;
              break;
            }
          }
          if (!anchorEl && (sibling.textContent || "").trim() === "\u9996\u9875") {
            anchorEl = sibling;
          }
        }
        if (anchorEl) break;
        sibling = sibling.nextElementSibling;
      }
      if (!anchorEl) anchorEl = burger;
      const btn = document.createElement("button");
      btn.id = "fnos-refresh-btn";
      btn.title = "\u5237\u65B0\u9875\u9762";
      btn.style.cssText = "background:none;border:none;cursor:pointer;display:inline-flex;align-items:center;justify-content:center;padding:4px 8px;margin-left:4px;border-radius:6px;transition:background .15s;color:var(--fnos-titlebar-icon,#666);vertical-align:middle;font-size:14px;line-height:1;position:relative;top:2px;";
      btn.innerHTML = '<svg width="16" height="16" viewBox="0 0 16 16" fill="none"><path d="M13.65 2.35A7.96 7.96 0 0 0 8 0C3.58 0 0 3.58 0 8s3.58 8 8 8c3.73 0 6.84-2.55 7.73-6h-2.08A5.99 5.99 0 0 1 8 14 6 6 0 1 1 8 2c1.66 0 3.14.69 4.22 1.78L9 7h7V0l-2.35 2.35z" fill="currentColor"/></svg>';
      btn.addEventListener("mouseenter", () => {
        btn.style.background = "rgba(0,0,0,.06)";
      });
      btn.addEventListener("mouseleave", () => {
        btn.style.background = "none";
      });
      btn.addEventListener("click", (e) => {
        e.preventDefault();
        e.stopPropagation();
        try {
          refreshCarouselPosters();
        } catch {
        }
        location.reload();
      });
      (_b = anchorEl.parentNode) == null ? void 0 : _b.insertBefore(btn, anchorEl.nextSibling);
      log("Refresh button injected after anchor (burger/\u9996\u9875)");
    };
    injectRefreshButton();
    [1e3, 3e3, 6e3].forEach((t2) => setTimeout(injectRefreshButton, t2));
    const _refreshObsTimer = 0;
    const _refreshObserver = new MutationObserver(() => {
      window.setTimeout(injectRefreshButton, 200);
    });
    _refreshObserver.observe(document.body, { childList: true, subtree: true });
    window.addEventListener("beforeunload", () => _refreshObserver.disconnect());
    let _burgerObsTimer = 0;
    const _burgerObserver = new MutationObserver(() => {
      clearTimeout(_burgerObsTimer);
      _burgerObsTimer = window.setTimeout(ensureBurgerVisible, 120);
    });
    _burgerObserver.observe(document.body, { childList: true, subtree: true });
    window.addEventListener("beforeunload", () => _burgerObserver.disconnect());
    const hideStaleViews = () => {
      const vw = window.innerWidth, vh = window.innerHeight;
      if (document.querySelector("video")) {
        log("hideStaleViews: SKIP \u2014 <video> present, avoid hiding video page");
        return;
      }
      if (document.querySelector('.videoPlayer, .playerPage, #videoPlayer, [data-itemtype="Video"]')) {
        log("hideStaleViews: SKIP \u2014 video container present");
        return;
      }
      const candidates = [];
      const all = document.querySelectorAll("*");
      for (let i = 0; i < all.length; i++) {
        const el = all[i];
        const cs = getComputedStyle(el);
        if (cs.position !== "absolute") continue;
        const rect = el.getBoundingClientRect();
        if (rect.width < vw * 0.8 || rect.height < vh * 0.8) continue;
        if (el.closest('[id^="fnos-"], [id^="fntv-"]')) continue;
        if (el.classList.contains("absolute")) continue;
        if (el.querySelector("video")) continue;
        candidates.push(el);
      }
      const byParent = /* @__PURE__ */ new Map();
      for (const el of candidates) {
        const p = el.parentElement;
        if (!p) continue;
        if (!byParent.has(p)) byParent.set(p, []);
        byParent.get(p).push(el);
      }
      for (const [parent, views] of byParent) {
        if (views.length < 2) continue;
        const _lastHasDetail = !!views[views.length - 1].querySelector('[data-id="details"], .fnos-season-2col, .card-root');
        for (let i = 0; i < views.length - 1; i++) {
          const _v = views[i];
          if (!_lastHasDetail && _v.querySelector('[data-id="details"], .fnos-season-2col, .card-root')) {
            log("hideStaleViews: SKIP \u2014 \u89C6\u56FE\u542B\u771F\u5B9E\u8BE6\u60C5\u5185\u5BB9, \u907F\u514D\u767D\u5C4F | class=", _v.className.slice(0, 40));
            continue;
          }
          if (getComputedStyle(_v).display !== "none") {
            _v.style.display = "none";
            log("hideStaleViews: hid stacked view", i + 1, "/", views.length, "| class=", _v.className.slice(0, 40));
          }
        }
      }
    };
    const closeDrawer = () => {
      const d = document.querySelector('.fixed.inset-0[class*="lg:!hidden"]');
      if (d && d.classList.contains("drawer-open")) {
        animateCloseDrawer(d);
        log("NAV -> DRAWER CLOSED (anim)");
      }
    };
    const ensureHomepageEnhanced = () => {
      if (!/^\/v\/?($|\?|#)/.test(location.pathname)) return;
      const healthy = !!(S.carouselContainer && document.body.contains(S.carouselContainer) && S.carouselInited);
      if (healthy) {
        S.leftHome = false;
        resumeCarousel();
        return;
      }
      S.leftHome = false;
      try {
        destroyCarousel();
      } catch (_) {
      }
      if (S.carouselWrapper && S.apiShows.length > 0) {
        if (document.body.contains(S.carouselWrapper)) {
          S.carouselInited = true;
          S.carouselRevealed = true;
          resumeCarousel();
          log("[lc-950] wrapper \u4ECD\u6302\u8F7D, \u76F4\u63A5 resume(\u96F6\u91CD\u8F7D, \u6D77\u62A5\u4FDD\u7559)");
          return;
        }
        const target = findMediaLibrarySection();
        if (target) {
          try {
            target.innerHTML = "";
            target.appendChild(S.carouselWrapper);
            S.carouselInited = true;
            S.carouselRevealed = true;
            resumeCarousel();
            log("[lc-950] \u590D\u7528\u6E38\u79BB wrapper \u6302\u56DE\u65B0 section(\u96F6\u91CD\u8F7D, \u6D77\u62A5/\u7B80\u4ECB\u4FDD\u7559)");
            return;
          } catch (_) {
          }
        }
      }
      if (S.carouselWrapper) {
        try {
          S.carouselWrapper.remove();
        } catch (_) {
        }
      }
      S.carouselContainer = null;
      S.carouselWrapper = null;
      S.carouselInited = false;
      S.carouselRevealed = true;
      let _tries = 0;
      const rebuild = () => {
        _tries++;
        const target = findMediaLibrarySection();
        if (!target) {
          if (_tries <= 6) {
            setTimeout(rebuild, 250);
            return;
          }
          const heads = document.querySelectorAll("strong,h2,h3").length;
          const known = document.querySelectorAll(".relative.flex.flex-col.gap-6 > div").length;
          log("[lc-939] ensureHomepageEnhanced: \u91CD\u8BD5 6 \u6B21\u4ECD\u672A\u627E\u5230\u5A92\u4F53\u5E93\u533A\u5757, \u653E\u5F03\u91CD\u5EFA; diag headings=" + heads + " knownLayoutDivs=" + known + " pathname=" + location.pathname);
          return;
        }
        const diagShows = (S.apiShows || []).slice(0, 12).map((s) => ({ t: (s.title || "").substring(0, 8), hasBlob: !!s._backdropBlob, portrait: !!s._backdropIsPortrait, back: !!s.backdrop }));
        log("[lc-939] ensureHomepageEnhanced \u91CD\u5EFA\u524D S.apiShows.len=", S.apiShows.length, "sample=", JSON.stringify(diagShows));
        injectCarousel();
        log("ensureHomepageEnhanced: \u5DF2\u5F3A\u5236\u91CD\u6CE8\u5165\u8F6E\u64AD(\u8FD4\u56DE\u9996\u9875\u4E0D\u518D\u89E6\u53D1 backdrop \u7F51\u7EDC\u91CD\u62C9/\u5237\u65B0)");
      };
      rebuild();
      if (S.apiShows.length === 0) {
        S.apiLoaded = false;
        S.carouselRevealed = false;
        fetchShowsViaIPC(location.origin).then(() => {
        }).catch((e) => log("[lc-939] ensureHomepageEnhanced \u91CD\u65B0\u62C9\u53D6\u5F02\u5E38:", e));
      }
    };
    try {
      const _ps = history.pushState, _rs = history.replaceState;
      const _stopCarouselOffHome = (newHref) => {
        const h = newHref || location.href;
        let p = "";
        try {
          p = new URL(h, location.origin).pathname;
        } catch (_) {
          p = location.pathname;
        }
        if (p === "/v" || p === "/v/") return;
        try {
          destroyCarousel();
        } catch (_) {
        }
      };
      history.pushState = function(...a) {
        const prevPath = location.pathname;
        const newHref = a && a.length >= 3 && typeof a[2] === "string" ? a[2] : location.href;
        _ps.apply(this, a);
        logNav("pushState");
        if ((prevPath === "/v" || prevPath === "/v/") && newHref) {
          const np = newHref.indexOf("?") >= 0 ? newHref.split("?")[0] : newHref;
          if (np !== "/v" && np !== "/v/") S.leftHome = true;
        }
        runPageTransition(isDetailPage());
        setTimeout(ensureBurgerVisible, 300);
        setTimeout(closeDrawer, 300);
        setTimeout(hideStaleViews, 400);
        setTimeout(ensureHomepageEnhanced, 350);
        _stopCarouselOffHome(newHref);
        _scheduleTopLeftAfterNav();
        applyDetailBeautify();
        scheduleEpBackfill();
      };
      history.replaceState = function(...a) {
        const prevPath = location.pathname;
        const newHref = a && a.length >= 3 && typeof a[2] === "string" ? a[2] : location.href;
        _rs.apply(this, a);
        logNav("replaceState");
        if ((prevPath === "/v" || prevPath === "/v/") && newHref) {
          const np = newHref.indexOf("?") >= 0 ? newHref.split("?")[0] : newHref;
          if (np !== "/v" && np !== "/v/") S.leftHome = true;
        }
        runPageTransition(isDetailPage());
        setTimeout(closeDrawer, 300);
        setTimeout(hideStaleViews, 400);
        setTimeout(ensureHomepageEnhanced, 350);
        _stopCarouselOffHome(newHref);
        _scheduleTopLeftAfterNav();
        applyDetailBeautify();
        scheduleEpBackfill();
      };
      window.addEventListener("popstate", () => {
        logNav("popstate");
        runPageTransition(isDetailPage());
        setTimeout(ensureBurgerVisible, 300);
        setTimeout(closeDrawer, 300);
        setTimeout(hideStaleViews, 400);
        _scheduleTopLeftAfterNav();
        setTimeout(ensureHomepageEnhanced, 350);
        applyDetailBeautify();
        scheduleEpBackfill();
      });
      window.addEventListener("hashchange", () => logNav("hashchange"));
      setTimeout(hideStaleViews, 1500);
    } catch (e) {
      log("NAV hook err", String(e).substring(0, 60));
    }
    if (isDetailPage()) {
      backfillDetailLogo();
      applyDetailBeautify();
      scheduleEpBackfill();
      [600, 1500, 3e3].forEach((ms) => setTimeout(() => {
        backfillDetailLogo();
        scheduleEpBackfill();
      }, ms));
    }
    let _detailGlassTimer = 0;
    const _detailObs = new MutationObserver(() => {
      clearTimeout(_detailGlassTimer);
      _detailGlassTimer = window.setTimeout(() => {
        if (isDetailPage()) {
          backfillDetailLogo();
          ensureEpFixButton();
        }
      }, 200);
    });
    _detailObs.observe(document.body, { childList: true, subtree: true });
    armBootCover();
    injectCarousel();
    fetchShowsViaIPC(base).then(() => {
      if (S.apiShows.length === 0) {
        log("API empty");
        return;
      }
      log("got", S.apiShows.length, "shows from API (carousel revealed by fetchShowsViaIPC)");
      if (!S.carouselInited && S.carouselRevealed) {
        S.carouselInited = false;
        injectCarousel();
      }
    }).catch((e) => log("fetch error:", e));
    function refreshCarouselPosters() {
      if (S.apiLoading) return;
      if (document.hidden) return;
      if (!S.carouselContainer || !document.body.contains(S.carouselContainer)) return;
      S.apiLoaded = false;
      S.carouselRevealed = false;
      const base2 = location.origin;
      log("carousel refresh: re-fetching");
      fetchShowsViaIPC(base2).then(() => {
        if (S.apiShows.length === 0) return;
        log("carousel refresh: got", S.apiShows.length, "shows");
        if (!S.carouselInited && S.carouselRevealed) {
          S.carouselInited = false;
          injectCarousel();
        }
      }).catch((e) => log("carousel refresh error:", e));
    }
    const CAROUSEL_REFRESH_MS = 10 * 60 * 1e3;
    setInterval(refreshCarouselPosters, CAROUSEL_REFRESH_MS);
    const AUTO_RELOAD_MS = 10 * 60 * 1e3;
    setInterval(() => {
      if (document.hidden) return;
      const vid = document.querySelector("video");
      if (vid && !vid.paused) return;
      log("[lc-932] \u5B9A\u65F6\u6574\u9875\u91CD\u8F7D(\u6BCF 10 \u5206\u949F)");
      try {
        location.reload();
      } catch (_) {
      }
    }, AUTO_RELOAD_MS);
    wheelToScroll();
    [2e3, 4e3, 8e3].forEach((ms) => setTimeout(wheelToScroll, ms));
    const _isHomePath = () => {
      const p = location.pathname;
      return p === "/v" || p === "/v/";
    };
    let _wtsTimer = 0;
    new MutationObserver(() => {
      clearTimeout(_wtsTimer);
      _wtsTimer = window.setTimeout(wheelToScroll, 350);
      if (!_isHomePath()) return;
      if (S.carouselContainer && !document.body.contains(S.carouselContainer)) {
        log("carousel lost, re-inject");
        destroyCarousel();
        S.carouselContainer = null;
        S.carouselInited = false;
      }
      if (!S.carouselInited && !(S.apiLoaded && !S.carouselRevealed)) injectCarousel();
    }).observe(document.body, { childList: true, subtree: true });
    setInterval(() => {
      wheelToScroll();
      if (!_isHomePath()) return;
      if (S.carouselContainer && !document.body.contains(S.carouselContainer)) {
        log("watchdog: carousel lost");
        destroyCarousel();
        S.carouselContainer = null;
        S.carouselInited = false;
        injectCarousel();
      }
    }, 5e3);
    window._fntvDiag = {
      get apiShows() {
        return S.apiShows;
      },
      get apiLoaded() {
        return S.apiLoaded;
      },
      get carouselInited() {
        return S.carouselInited;
      },
      get carouselRevealed() {
        return S.carouselRevealed;
      },
      get carouselContainer() {
        return S.carouselContainer;
      },
      get leftHome() {
        return S.leftHome;
      },
      get onHome() {
        return /^\/v\/?($|\?|#)/.test(location.pathname);
      },
      get carouselWrapper() {
        return S.carouselWrapper;
      },
      get mediaLibrarySectionFound() {
        return !!findMediaLibrarySection();
      },
      // [lc-940] 手动强制重建轮播: 若复现「路径B返回首页不显示」后调用它仍修不好 → 是重建逻辑/数据问题;
      //   若调用后修好了 → 是「返回首页未触发重建」(触发器问题), 二者对症不同。
      forceRebuild: () => {
        try {
          ensureHomepageEnhanced();
          return "ok";
        } catch (e) {
          return String(e);
        }
      },
      // [lc-940] 一键快照: 返回首页后轮播为什么没显示, 看这一份即可定位
      rebuildSnapshot: () => ({
        pathname: location.pathname,
        onHome: /^\/v\/?($|\?|#)/.test(location.pathname),
        leftHome: S.leftHome,
        apiShowsLen: (S.apiShows || []).length,
        apiShowsWithBlob: (S.apiShows || []).filter((s) => !!s._backdropBlob).length,
        carouselInited: S.carouselInited,
        carouselContainerAttached: !!(S.carouselContainer && document.body.contains(S.carouselContainer)),
        carouselWrapperAttached: !!(S.carouselWrapper && document.body.contains(S.carouselWrapper)),
        mediaLibrarySectionFound: !!findMediaLibrarySection(),
        isModalOpen: isModalOpen()
      }),
      dumpBackdropState: () => (S.apiShows || []).map((s) => ({
        t: (s.title || "").substring(0, 10),
        hasBlob: !!s._backdropBlob,
        blobHead: (s._backdropBlob || "").substring(0, 50),
        portrait: !!s._backdropIsPortrait,
        hasBack: !!s.backdrop,
        backHead: (s.backdrop || "").substring(0, 50)
      })),
      // [lc-984] 清晰度胶囊诊断: 标题后没出现胶囊时跑它, 看原生角标是否被文本启发式命中、标题 p 是谁
      epResolution: () => epResolutionDiag()
    };
    log("[lc-940][DIAG] window._fntvDiag \u5DF2\u66B4\u9732, \u4F7F\u7528: _fntvDiag.rebuildSnapshot() / _fntvDiag.dumpBackdropState()");
    const _syncVideoActiveClass = () => {
      const hasVideo = !!document.querySelector("video");
      document.documentElement.classList.toggle("fnos-video-active", hasVideo);
    };
    _syncVideoActiveClass();
    setInterval(_syncVideoActiveClass, 1e3);
  }
  registerHook("onReady" /* OnReady */, handle2);

  // src/preload/plugins/watchHistory.ts
  init_electron();
  var LOG = "[WatchHistory]";
  var ENTRY_ID = "fntv-wh-entry";
  var PANEL_ID2 = "fntv-wh";
  try {
    console.log("[WatchHistory] \u63D2\u4EF6\u811A\u672C\u5DF2\u52A0\u8F7D (lc-723, \u53F3\u4E0A\u89D2\u6309\u94AE=body\u7EA7\u6D6E\u5C42+window\u6355\u83B7\u59D4\u6258)");
  } catch {
  }
  var grad = (a, b) => `linear-gradient(145deg,${a},${b})`;
  var $ = (id) => document.getElementById(id);
  function detectLight() {
    try {
      const html = document.documentElement;
      if (html.getAttribute("semi-mode") === "dark" || html.className.includes("dark")) return false;
      if (html.getAttribute("semi-mode") === "light" || html.className.includes("light")) return true;
      const el = document.querySelector(".fnos-tv-page") || document.body;
      if (el) {
        const cs = getComputedStyle(el);
        const m = cs.backgroundColor.match(/rgba?\((\d+),\s*(\d+),\s*(\d+)/);
        if (m) {
          const r = parseInt(m[1], 10) / 255, g = parseInt(m[2], 10) / 255, b = parseInt(m[3], 10) / 255;
          const lum = 0.2126 * r + 0.7152 * g + 0.0722 * b;
          if (lum > 0.5) return true;
          if (lum < 0.35) return false;
        }
      }
      for (const target of [document.body, document.documentElement]) {
        if (!target) continue;
        const cs = getComputedStyle(target);
        const bg = cs.backgroundColor;
        if (!bg || bg === "transparent" || bg === "rgba(0, 0, 0, 0)") continue;
        const m = bg.match(/rgba?\((\d+),\s*(\d+),\s*(\d+)/);
        if (m) {
          const r = parseInt(m[1], 10) / 255, g = parseInt(m[2], 10) / 255, b = parseInt(m[3], 10) / 255;
          return 0.2126 * r + 0.7152 * g + 0.0722 * b > 0.5;
        }
      }
    } catch {
    }
    return false;
  }
  var STAR_PATH = "M12 17.27L18.18 21l-1.64-7.03L22 9.24l-7.19-.61L12 2 9.19 8.63 2 9.24l5.46 4.73L5.82 21z";
  function starsSVG(r) {
    let h = "";
    for (let i = 1; i <= 5; i++) h += `<svg viewBox="0 0 24 24" class="${i <= r ? "" : "off"}"><path d="${STAR_PATH}"/></svg>`;
    return h;
  }
  var SAMPLE2 = [
    {
      name: "\u6C99\u4E18 2",
      type: "\u7535\u5F71",
      last: "3 \u5929\u524D",
      prog: 0.68,
      art: grad("#3a2a1a", "#120c08"),
      fn: {
        year: 2024,
        genres: ["\u79D1\u5E7B", "\u5192\u9669"],
        cast: ["\u63D0\u83AB\u897F\xB7\u67E5\u62C9\u6885", "\u8D5E\u8FBE\u4E9A"],
        ratings: { tmdb: 8, tmdbVotes: 4321, douban: 8, doubanVotes: 35e4 },
        overview: "\u4FDD\u7F57\xB7\u5384\u5D14\u8FEA\u8054\u5408\u5951\u59AE\u4E0E\u5F17\u96F7\u66FC\u4EBA\uFF0C\u8E0F\u4E0A\u590D\u4EC7\u4E0E\u62EF\u6551\u5B87\u5B99\u4E4B\u8DEF\uFF0C\u5728\u6C99\u6F20\u661F\u7403\u7684\u6743\u8C0B\u4E0E\u4FE1\u4EF0\u95F4\u6289\u62E9\u3002"
      },
      myRating: 4,
      myReview: "\u89C6\u6548\u5C01\u795E\uFF0C\u6C99\u4E18\u7F8E\u5B66\u62C9\u6EE1\uFF0C\u4E2D\u6BB5\u8282\u594F\u504F\u6162\u4F46\u6536\u5C3E\u6709\u529B\u3002",
      sessions: [["08-21 22:14", "01:02:11 / 01:46:00"], ["08-19 21:40", "00:38:00 / 01:46:00"]]
    },
    {
      name: "\u7E41\u82B1",
      type: "\u5267\u96C6",
      last: "5 \u5929\u524D",
      prog: 0.34,
      art: grad("#3a1a2a", "#140810"),
      fn: {
        year: 2023,
        genres: ["\u5267\u60C5", "\u5E74\u4EE3"],
        cast: ["\u80E1\u6B4C", "\u9A6C\u4F0A\u740D", "\u5510\u5AE3"],
        ratings: { tmdb: 8.4, tmdbVotes: 3098, douban: 8.4, doubanVotes: 12e4 },
        overview: "\u4E0A\u4E16\u7EAA\u4E5D\u5341\u5E74\u4EE3\u7684\u4E0A\u6D77\uFF0C\u963F\u5B9D\u4ECE\u8857\u5934\u5C0F\u8D29\u6210\u957F\u4E3A\u5546\u754C\u5DE8\u64D8\uFF0C\u5728\u65F6\u4EE3\u6D6A\u6F6E\u4E0E\u513F\u5973\u60C5\u957F\u4E2D\u6C89\u6D6E\u3002"
      },
      myRating: 5,
      myReview: "\u6CAA\u8BED\u7248\u5473\u9053\u7EDD\u4E86\uFF0C\u738B\u5BB6\u536B\u7684\u8154\u8C03\u6251\u9762\u800C\u6765\u3002",
      sessions: [["08-19 20:50", "00:14:20 / 00:45:00"], ["08-18 21:10", "00:00:00 / 00:45:00"]]
    },
    {
      name: "\u5468\u5904\u9664\u4E09\u5BB3",
      type: "\u7535\u5F71",
      last: "4 \u5929\u524D",
      prog: 0.91,
      art: grad("#1a2a3a", "#081018"),
      fn: {
        year: 2023,
        genres: ["\u52A8\u4F5C", "\u72AF\u7F6A"],
        cast: ["\u962E\u7ECF\u5929"],
        ratings: { tmdb: 8.1, tmdbVotes: 2765, douban: 8.2, doubanVotes: 6e5 },
        overview: "\u901A\u7F09\u72AF\u9648\u6842\u6797\u5728\u751F\u547D\u5C3D\u5934\u51B3\u5B9A\u94F2\u9664\u6392\u5728\u81EA\u5DF1\u4E4B\u524D\u7684\u4E24\u540D\u5934\u53F7\u7F6A\u72AF\uFF0C\u5B8C\u6210\u4E00\u573A\u8840\u8272\u6551\u8D4E\u3002"
      },
      myRating: 5,
      myReview: "\u723D\u3002\u9AD8\u6F6E\u620F\u6BB5\u843D\u582A\u79F0\u5E74\u5EA6\u540D\u573A\u9762\u3002",
      sessions: [["08-20 23:30", "01:45:00 / 01:54:00"]]
    },
    {
      name: "\u846C\u9001\u7684\u8299\u8389\u83B2",
      type: "\u52A8\u6F2B",
      last: "\u4E0A\u5468",
      prog: 0.45,
      art: grad("#2a1a3a", "#100818"),
      fn: {
        year: 2023,
        genres: ["\u5947\u5E7B", "\u5192\u9669"],
        cast: ["\u539F\u83DC\u4E43\u7FBD", "\u5C0F\u6797\u4EB2\u5F18"],
        ratings: { tmdb: 9, tmdbVotes: 5120, douban: 9.3, doubanVotes: 2e5 },
        overview: "\u4EBA\u7C7B\u9B54\u6CD5\u4F7F\u4E0E\u7CBE\u7075\u6218\u58EB\u8299\u8389\u83B2\u8E0F\u4E0A\u91CD\u6E29\u5DF2\u6545\u52C7\u8005\u8DB3\u8FF9\u7684\u65C5\u7A0B\uFF0C\u8FFD\u95EE\u751F\u547D\u4E0E\u9057\u5FD8\u7684\u610F\u4E49\u3002"
      },
      myRating: 4,
      myReview: '\u628A"\u65F6\u95F4"\u8BB2\u5F97\u8FD9\u4E48\u6E29\u67D4\u7684\u5192\u9669\u756A\u4E0D\u591A\u89C1\u3002',
      sessions: [["08-14 19:00", "00:13:00 / 00:24:00"]]
    },
    {
      name: "\u5965\u672C\u6D77\u9ED8",
      type: "\u7535\u5F71",
      last: "\u4E0A\u5468",
      prog: 0.12,
      art: grad("#2a2a1a", "#101008"),
      fn: {
        year: 2023,
        genres: ["\u4F20\u8BB0", "\u5386\u53F2"],
        cast: ["\u57FA\u91CC\u5B89\xB7\u58A8\u83F2"],
        ratings: { tmdb: 8.8, tmdbVotes: 6410, douban: 8.9, doubanVotes: 5e5 },
        overview: "\u539F\u5B50\u5F39\u4E4B\u7236\u5965\u672C\u6D77\u9ED8\u5728\u8363\u8000\u4E0E\u826F\u77E5\u3001\u653F\u6CBB\u4E0E\u79D1\u5B66\u4E4B\u95F4\u88AB\u6495\u626F\u7684\u4E00\u751F\u3002"
      },
      myRating: 0,
      myReview: "",
      sessions: [["08-13 21:00", "00:14:00 / 03:00:00"]]
    },
    {
      name: "\u6D41\u6D6A\u5730\u7403 2",
      type: "\u7535\u5F71",
      last: "2 \u5468\u524D",
      prog: 1,
      art: grad("#10283a", "#04101c"),
      fn: {
        year: 2023,
        genres: ["\u79D1\u5E7B", "\u707E\u96BE"],
        cast: ["\u5434\u4EAC", "\u5218\u5FB7\u534E", "\u674E\u96EA\u5065"],
        ratings: { tmdb: 8.3, tmdbVotes: 8844, douban: 8.3, doubanVotes: 8e5 },
        overview: "\u592A\u9633\u5371\u673A\u6765\u4E34\u524D\uFF0C\u4EBA\u7C7B\u542F\u52A8\u5E26\u7740\u5730\u7403\u9003\u79BB\u7684\u65B9\u821F\u8BA1\u5212\uFF0C\u5728\u5206\u88C2\u4E0E\u56E2\u7ED3\u95F4\u8D4C\u4E0A\u6587\u660E\u5B58\u7EED\u3002"
      },
      myRating: 5,
      myReview: "\u4E2D\u56FD\u79D1\u5E7B\u7684\u5929\u82B1\u677F\uFF0C\u592A\u7A7A\u7535\u68AF\u90A3\u6BB5\u503C\u56DE\u7968\u4EF7\u3002",
      sessions: [["08-08 20:00", "03:00:00 / 03:00:00"]]
    },
    {
      name: "\u5E86\u4F59\u5E74",
      type: "\u5267\u96C6",
      last: "2 \u5468\u524D",
      prog: 0.78,
      art: grad("#2a2410", "#100c04"),
      fn: {
        year: 2019,
        genres: ["\u53E4\u88C5", "\u6743\u8C0B"],
        cast: ["\u5F20\u82E5\u6600", "\u674E\u6C81"],
        ratings: { tmdb: 7.9, tmdbVotes: 1533, douban: 7.9, doubanVotes: 4e5 },
        overview: "\u73B0\u4EE3\u9752\u5E74\u9B42\u7A7F\u67B6\u7A7A\u738B\u671D\uFF0C\u4EE5\u624D\u5B66\u4E0E\u673A\u53D8\u5728\u6CE2\u8C32\u4E91\u8BE1\u7684\u671D\u5802\u4E2D\u8D70\u51FA\u81EA\u5DF1\u7684\u4EBA\u751F\u3002"
      },
      myRating: 4,
      myReview: "\u8F7B\u677E\u53C8\u5E26\u8111\uFF0C\u4E8C\u5237\u4F9D\u65E7\u4E0A\u5934\u3002",
      sessions: [["08-07 21:30", "00:35:00 / 00:45:00"]]
    },
    {
      name: "\u95F4\u8C0D\u8FC7\u5BB6\u5BB6",
      type: "\u52A8\u6F2B",
      last: "3 \u5468\u524D",
      prog: 0.56,
      art: grad("#3a2010", "#140a04"),
      fn: {
        year: 2022,
        genres: ["\u641E\u7B11", "\u65E5\u5E38"],
        cast: ["\u6C5F\u53E3\u62D3\u4E5F", "\u79CD\u5D0E\u6566\u7F8E"],
        ratings: { tmdb: 9, tmdbVotes: 5120, douban: 9, doubanVotes: 15e4 },
        overview: "\u95F4\u8C0D\u3001\u6740\u624B\u4E0E\u8BFB\u5FC3\u8D85\u80FD\u529B\u5C11\u5973\uFF0C\u4E3A\u5404\u81EA\u4EFB\u52A1\u4F2A\u88C5\u6210\u4E00\u5BB6\u4EBA\uFF0C\u5374\u610F\u5916\u6536\u83B7\u771F\u6B63\u7684\u6E29\u6696\u3002"
      },
      myRating: 5,
      myReview: "\u963F\u5C3C\u4E9A\u8868\u60C5\u5305\u672C\u5305\uFF0C\u5168\u5BB6\u6700\u840C\u3002",
      sessions: [["08-01 18:00", "00:13:00 / 00:24:00"]]
    },
    {
      name: "\u6EE1\u6C5F\u7EA2",
      type: "\u7535\u5F71",
      last: "\u4E0A\u6708",
      prog: 1,
      art: grad("#3a1010", "#140404"),
      fn: {
        year: 2023,
        genres: ["\u5267\u60C5", "\u60AC\u7591"],
        cast: ["\u6C88\u817E", "\u6613\u70CA\u5343\u73BA"],
        ratings: { tmdb: 7, tmdbVotes: 2207, douban: 7, doubanVotes: 45e4 },
        overview: "\u5357\u5B8B\u7ECD\u5174\u5E74\u95F4\uFF0C\u4E00\u573A\u523A\u6740\u5F15\u7206\u5C42\u5C42\u9634\u8C0B\uFF0C\u5C0F\u5175\u4E0E\u5BB0\u76F8\u5728\u5C01\u95ED\u5B85\u9662\u91CC\u4E0A\u6F14\u751F\u6B7B\u535A\u5F08\u3002"
      },
      myRating: 4,
      myReview: "\u53CD\u8F6C\u5BC6\u96C6\uFF0C\u6700\u540E\u5168\u519B\u8BF5\u8BCD\u90A3\u523B\u9E21\u76AE\u7599\u7629\u8D77\u6765\u4E86\u3002",
      sessions: [["07-20 19:00", "02:40:00 / 02:40:00"]]
    }
  ];
  var SIDEBAR_BTN_CSS = "box-sizing:border-box;width:100%;padding:10px 12px;border-radius:12px;cursor:pointer;background:var(--fnos-sidebar-btn-bg)!important;color:#fff;font-size:13px;font-weight:600;border:1px solid rgba(255,255,255,.28);backdrop-filter:blur(14px);-webkit-backdrop-filter:blur(14px);box-shadow:0 4px 16px rgba(0,0,0,.18);text-align:center;";
  function injectEntry() {
    if ($(ENTRY_ID)) return true;
    const ctrl = document.getElementById("fnos-sidebar-actions");
    if (!ctrl) return false;
    const settingsBtn = document.getElementById("fnos-settings-btn");
    const btn = document.createElement("button");
    btn.id = ENTRY_ID;
    btn.type = "button";
    btn.textContent = "\u{1F550} \u89C2\u5F71\u8BB0\u5F55";
    btn.style.cssText = SIDEBAR_BTN_CSS;
    btn.addEventListener("click", (e) => {
      e.preventDefault();
      e.stopPropagation();
      openPanel();
      const closeSb = window.fntvCloseSidebar;
      if (typeof closeSb === "function") closeSb();
    });
    if (settingsBtn && settingsBtn.parentElement === ctrl) {
      ctrl.insertBefore(btn, settingsBtn.nextSibling);
    } else {
      ctrl.prepend(btn);
    }
    logger_default.info(LOG, "\u4FA7\u8FB9\u680F\u5165\u53E3\u5DF2\u6CE8\u5165\u5230 #fnos-sidebar-actions\uFF08\u4F4D\u4E8E\u300C\u8BBE\u7F6E\u300D\u4E0B\u65B9\uFF09");
    return true;
  }
  function startKeepAlive() {
    setInterval(() => {
      try {
        if (!$(ENTRY_ID)) injectEntry();
      } catch {
      }
    }, 3e3);
  }
  var panelBuilt = false;
  var curData = SAMPLE2.slice();
  var curFilter = "\u5168\u90E8";
  var curIdx = 0;
  var curRating = 0;
  var WH_CSS = `
#${PANEL_ID2}{position:fixed;inset:0;z-index:2147483640;display:none;overflow:hidden;
  font-family:-apple-system,"SF Pro Display","PingFang SC","Microsoft YaHei",sans-serif;
  -webkit-font-smoothing:antialiased;color:var(--wh-text);
  /* [lc-1013] \u9762\u677F\u5E95 = \u73BB\u7483\u6750\u8D28\uFF1Atint \u534A\u900F\u5E95 + 165deg \u4EAE\u5EA6\u5149\u6CFD\u6E10\u53D8 + \u771F\u5B9E backdrop blur
     \uFF08\u6A21\u7CCA\u7684\u662F\u9762\u677F\u540E\u65B9\u7684 fnOS \u9875\u9762/\u684C\u9762\uFF09\u3002paintBg() \u4F1A\u4EE5\u540C\u6B3E\u884C\u5185 !important \u91CD\u6D82\uFF0C
     JS/CSS \u53CC\u4EFD\u4FDD\u6301\u4E00\u81F4\uFF1B\u6DF1\u6D45\u4E24\u5957\u53D6\u503C\u5728\u4E0B\u65B9 --wh-glass-* \u53D8\u91CF\u3002 */
  background:linear-gradient(165deg,rgba(255,255,255,var(--wh-sheen1,.05)),rgba(255,255,255,var(--wh-sheen2,.012)))!important;
  background-color:var(--wh-glass-tint,rgba(15,15,20,.78))!important;
  backdrop-filter:blur(42px) saturate(150%) brightness(var(--wh-glass-bright,.82))!important;
  -webkit-backdrop-filter:blur(42px) saturate(150%) brightness(var(--wh-glass-bright,.82))!important;
  -webkit-app-region:no-drag} /* fnOS \u65E0\u8FB9\u6846\u7A97\u53E3\u9876\u90E8 drag \u533A\u52AB\u6301\u547D\u4E2D\u6D4B\u8BD5\uFF0C\u9762\u677F\u6574\u4F53 no-drag \u9632\u70B9\u51FB\u88AB\u62D6\u7A97\u53E3\u541E\u6389 */
#${PANEL_ID2}.show{display:block}
#${PANEL_ID2} *{box-sizing:border-box}
#${PANEL_ID2}{--wh-accent:#2997ff;--wh-bg:#1c1c1e;--wh-surface:rgba(255,255,255,.06);
  --wh-surface2:rgba(255,255,255,.1);--wh-text:#f5f5f7;--wh-text2:#a1a1a6;--wh-text3:#6e6e73;
  --wh-line:rgba(255,255,255,.1);--wh-bar-empty:linear-gradient(180deg,#3a3a3e,#2a2a2e);
  --wh-track:rgba(255,255,255,.16);--wh-tip:rgba(24,24,30,.85);--wh-detail:rgba(20,20,26,.78);--wh-star-empty:#3a3a3e;
  --wh-card-bg:rgba(255,255,255,.07);--wh-radius:18px;--wh-hm-0:rgba(255,255,255,.16);
  --wh-glass-tint:rgba(15,15,20,.78);--wh-sheen1:.05;--wh-sheen2:.012;--wh-glass-bright:.82;
  --wh-glass-shadow:.38;--wh-card-glass:rgba(255,255,255,.055);
  --wh-ring:rgba(255,255,255,.07);--wh-hi:rgba(255,255,255,.10);
  --wh-hm-1:#0e4429;--wh-hm-2:#006d32;--wh-hm-3:#26a641;--wh-hm-4:#39d353;
  --wh-hm-1a:#1a6b46;--wh-hm-2a:#0c9c49;--wh-hm-3a:#3fd56a;--wh-hm-4a:#6cf080;
  --wh-cell-border:rgba(255,255,255,.14)}
#${PANEL_ID2}.light{--wh-bg:#f5f5f7;--wh-surface:rgba(0,0,0,.04);--wh-surface2:rgba(0,0,0,.07);
  --wh-text:#1d1d1f;--wh-text2:#515154;--wh-text3:#86868b;--wh-line:rgba(0,0,0,.1);
  --wh-bar-empty:linear-gradient(180deg,#e3e3e8,#d2d2d7);--wh-track:rgba(0,0,0,.1);--wh-tip:rgba(255,255,255,.85);
  --wh-detail:rgba(250,250,254,.78);--wh-star-empty:#d2d2d7;--wh-card-bg:rgba(255,255,255,.55);--wh-hm-0:#ebedf0;--wh-hm-1:#9be9a8;--wh-hm-2:#40c463;--wh-hm-3:#30a14e;--wh-hm-4:#216e39;
  --wh-glass-tint:rgba(246,246,251,.66);--wh-sheen1:.10;--wh-sheen2:.028;--wh-glass-bright:1;
  --wh-glass-shadow:.16;--wh-card-glass:rgba(255,255,255,.5);
  --wh-ring:rgba(22,18,34,.08);--wh-hi:rgba(255,255,255,.55);
  --wh-hm-1a:#b6f0c2;--wh-hm-2a:#5fd07e;--wh-hm-3a:#3fae5e;--wh-hm-4a:#2a7d49;
  --wh-cell-border:rgba(27,31,35,.12)}

#${PANEL_ID2} .wh-main{position:absolute;inset:0;top:70px;overflow-y:auto;padding:0 0 60px;z-index:10}
#${PANEL_ID2} .wh-topbar{display:flex;align-items:flex-start;justify-content:flex-start;gap:24px;
  padding:26px 40px 14px;position:sticky;top:0;z-index:60;pointer-events:auto;
  background:inherit;transition:opacity .12s;
  -webkit-app-region:no-drag} /* fnOS \u65E0\u8FB9\u6846\u7A97\u53E3\u9876\u90E8\u662F drag \u62D6\u62FD\u533A\uFF0C\u9762\u677F\u9876\u680F\u5FC5\u987B no-drag \u624D\u80FD\u70B9\u51FB */
/* \u8BE6\u60C5\u4E3A\u6A21\u6001\u6D6E\u5C42\uFF1A\u6253\u5F00(wh-detail-open)\u65F6\u9690\u85CF\u9762\u677F\u5185\u5DE6\u4E0A\u89D2\u6807\u9898\u533A\uFF0C\u907F\u514D\u6D6E\u5728\u8BE6\u60C5\u9875\u6700\u4E0A\u5C42\u906E\u6321\u5185\u5BB9 */
#${PANEL_ID2}.wh-detail-open .wh-topbar{opacity:0;visibility:hidden;pointer-events:none}
#${PANEL_ID2} .wh-tb-left{display:flex;flex-direction:column;gap:2px}
#${PANEL_ID2} .wh-title-row{display:flex;align-items:center;gap:14px}
#${PANEL_ID2} .wh-title{font-size:38px;font-weight:700;letter-spacing:.3px;display:flex;align-items:center;gap:12px}
#${PANEL_ID2} .wh-title::before{content:'';display:inline-block;width:10px;height:10px;border-radius:3px;
  background:linear-gradient(135deg,var(--wh-accent),#7b5bff);flex-shrink:0}
#${PANEL_ID2} .wh-active-badge{font-size:13px;font-weight:500;color:var(--wh-accent);
  background:rgba(41,151,255,.1);border:1px solid rgba(41,151,255,.25);
  padding:3px 12px;border-radius:20px;white-space:nowrap;align-self:center;margin-top:6px}
#${PANEL_ID2} .wh-subtitle{font-size:13px;color:var(--wh-text2);margin-top:4px;
  display:flex;flex-wrap:wrap;align-items:center;gap:4px 14px;line-height:1.6}
#${PANEL_ID2} .wh-stat-item{display:inline-flex;align-items:baseline;gap:2px;white-space:nowrap}
#${PANEL_ID2} .wh-stat-item b{font-size:17px;font-weight:700;color:var(--wh-text);font-variant-numeric:tabular-nums}
#${PANEL_ID2} .wh-stat-item i{font-size:12px;font-style:normal;color:var(--wh-text3)}
#${PANEL_ID2} .wh-stat-sep{color:var(--wh-line);font-size:12px;margin:0 2px}

/* \u2550\u2550 \u53F3\u4E0A\u89D2\u64CD\u4F5C\u6D6E\u5C42\uFF08body \u7EA7\u72EC\u7ACB\u5C42\uFF0C\u4E0D\u5C5E\u9762\u677F DOM\uFF09\u2550\u2550
   \u542B\uFF1A\u5168\u90E8/\u7535\u5F71/\u5267\u96C6/\u52A8\u6F2B \u7B5B\u9009 + \u7ACB\u5373\u540C\u6B65 + \u5173\u95ED \u2715\uFF0C\u5171 6 \u4E2A\u539F\u751F <button>\u3002
   position:fixed + z-index 2147483641\uFF08\u6BD4\u9762\u677F #fntv-wh \u7684 2147483640 \u8FD8\u9AD8 1\uFF0C\u7EDD\u5BF9\u6700\u4E0A\u5C42\uFF09\uFF1B
   \u4E0D\u5728\u9762\u677F DOM \u6811\u5185 \u2192 \u9762\u677F\u4EFB\u4F55\u6837\u5F0F/\u8986\u76D6/\u4E8B\u4EF6\u94FE\u5747\u5F71\u54CD\u4E0D\u5230\u5B83\u3002
   \u4E8B\u4EF6\u7ED1\u5B9A\u5728 window \u6355\u83B7\u9636\u6BB5\uFF08\u89C1 bindWindowTopBtns\uFF09\uFF0C\u6700\u5916\u5C42\u5148\u6267\u884C\uFF0C\u514D\u75AB fnOS \u9875\u9762\u5C42\u62E6\u622A\u3002
   \u6D6E\u5C42\u81EA\u5E26\u4E3B\u9898\u53D8\u91CF\uFF08\u9762\u677F\u5916\u53D6\u4E0D\u5230 #fntv-wh \u4E0A\u7684 --wh-*\uFF09\uFF0C\u660E\u6697\u7531 openPanel \u540C\u6B65 .light \u7C7B\u3002 */
#fntv-wh-topbtns{--wh-surface:rgba(255,255,255,.07);--wh-surface2:rgba(255,255,255,.14);--wh-text:#f5f5f7;--wh-text2:#a1a1a6;--wh-text3:#6e6e73;--wh-accent:#2997ff;
  position:fixed;top:28px;right:28px;z-index:2147483641;
  display:flex;align-items:center;gap:8px;pointer-events:auto;
  background:rgba(18,18,23,.62) !important;border:1px solid rgba(255,255,255,.09);border-radius:29px;
  padding:0 12px;height:57px;box-sizing:border-box; /* \u9AD8\u5EA6\u4E0E\u5DE6\u4FA7"\u89C2\u5F71\u8BB0\u5F55"\u6807\u9898\u76D2\u5B50(57px)\u5BF9\u9F50\uFF0C\u6309\u94AE\u5782\u76F4\u5C45\u4E2D */
  backdrop-filter:blur(30px) saturate(150%);-webkit-backdrop-filter:blur(30px) saturate(150%);
  box-shadow:0 10px 30px rgba(0,0,0,.35);
  opacity:0;visibility:hidden;transform:translateY(-6px);transition:.15s;
  -webkit-app-region:no-drag} /* \u26A0\uFE0F \u5173\u952E\uFF1AfnOS \u65E0\u8FB9\u6846\u7A97\u53E3\u9876\u90E8\u662F drag \u62D6\u62FD\u533A\uFF0C\u6D6E\u5C42\u82E5\u4E0D no-drag\uFF0C\u70B9\u51FB\u4F1A\u88AB\u7CFB\u7EDF\u52AB\u6301\u4E3A"\u62D6\u52A8\u7A97\u53E3"\u800C\u975E\u6309\u94AE\u70B9\u51FB\uFF08hover \u6B63\u5E38\u4F46 click \u6C38\u4E0D\u89E6\u53D1\uFF09 */
#fntv-wh-topbtns.light{--wh-surface:rgba(255,255,255,.55);--wh-surface2:rgba(255,255,255,.78);--wh-text:#1d1d1f;--wh-text2:#6e6e73;--wh-text3:#86868b;--wh-accent:#0071e3;
  background:rgba(250,250,253,.62) !important} /* [lc-1013] \u73BB\u7483\u5316\uFF1A\u534A\u900F tint + blur \u53D6\u4EE3\u5B9E\u5FC3\uFF0C\u884C\u5185 !important \u4ECD\u5C01\u6B7B Glass UI \u5BF9 body>div \u7684 transparent \u8986\u76D6 */
#fntv-wh-topbtns.show{opacity:1;visibility:visible;transform:none}
#fntv-wh-topbtns button{-webkit-app-region:no-drag} /* \u6309\u94AE\u9010\u4E2A no-drag \u53CC\u4FDD\u9669\uFF08drag \u4E0D\u7EE7\u627F\uFF0C\u5B50\u5143\u7D20\u9700\u663E\u5F0F\u58F0\u660E\uFF09 */
/* \u26A0\uFE0F \u6D6E\u5C42\u989C\u8272\u5168\u90E8\u3010\u786C\u7F16\u7801\u3011\uFF0C\u4E0D\u4F9D\u8D56 var()\u2014\u2014fnOS \u73AF\u5883\u4E0B\u53D8\u91CF\u7EA7\u8054/\u8986\u76D6\u5F02\u5E38\u4F1A\u5BFC\u81F4
   background:var(--wh-accent) \u89E3\u6790\u5931\u8D25\u2192\u80CC\u666F\u56DE\u9000\u6D45\u8272\u2192\u767D\u5B57\u770B\u4E0D\u89C1\uFF08\u7528\u6237\u53CD\u9988"\u9009\u4E2D\u6807\u7B7E\u5B57\u4F53\u5168\u767D"\uFF09\u3002
   \u9009\u4E2D\u6001\u7EDF\u4E00\u6DF1\u84DD\u5E95+\u767D\u5B57\uFF0C\u660E\u6697\u6A21\u5F0F\u90FD\u6E05\u6670\u3002
   \u26A0\uFE0F CSS \u987A\u5E8F\uFF1Alight \u6A21\u5F0F\u89C4\u5219\u5FC5\u987B\u6392\u5728 dark \u89C4\u5219\u3010\u4E4B\u524D\u3011\u2014\u2014\u5426\u5219 light \u5BB9\u5668\u4E0B .light .wh-pill{background:#f0f0f2}
   \u4E0E .wh-pill.active{background:#0071e3} \u7279\u5F02\u6027\u76F8\u540C(1,2,0)\uFF0C\u6E90\u7801\u540E\u8005\u80DC\u51FA\u2192active \u80CC\u666F\u88AB light \u9ED8\u8BA4\u8986\u76D6\u2192\u767D\u5B57\u770B\u4E0D\u89C1\u3002
   \u6392\u5728\u524D\u9762\u540E\uFF0Cactive \u6C38\u8FDC\u5728 light \u9ED8\u8BA4\u4E4B\u540E\u80DC\u51FA\uFF08dark \u6A21\u5F0F\u65E0 .light \u7C7B\uFF0Cdark active \u76F4\u63A5\u547D\u4E2D\uFF09\u3002 */
#fntv-wh-topbtns.light .wh-pill{padding:9px 16px;border-radius:22px;font-size:14px;background:rgba(255,255,255,.55) !important;border:1px solid transparent;color:#6e6e73 !important;
  cursor:pointer;transition:.15s;white-space:nowrap;font-family:inherit}
#fntv-wh-topbtns.light .wh-pill:hover{background:rgba(255,255,255,.78) !important;color:#1d1d1f !important}
#fntv-wh-topbtns.light .wh-pill.active{background:#0071e3 !important;border-color:#0071e3 !important;color:#fff !important;font-weight:600}
#fntv-wh-topbtns .wh-pill{padding:9px 16px;border-radius:22px;font-size:14px;background:rgba(255,255,255,.08) !important;border:1px solid transparent;color:#a1a1a6 !important;
  cursor:pointer;transition:.15s;white-space:nowrap;font-family:inherit;backdrop-filter:blur(18px) saturate(150%);-webkit-backdrop-filter:blur(18px) saturate(150%)}
#fntv-wh-topbtns .wh-pill:hover{background:rgba(255,255,255,.15) !important;color:#f5f5f7 !important}
#fntv-wh-topbtns .wh-pill.active{background:#0071e3 !important;border-color:#0071e3 !important;color:#fff !important;font-weight:600}
#fntv-wh-topbtns .wh-close{position:relative;z-index:5;flex:none;cursor:pointer;padding:8px 10px;
  font-size:20px;line-height:1;color:#a1a1a6;
  display:flex;align-items:center;justify-content:center;
  user-select:none;-webkit-user-select:none;pointer-events:auto;transition:color .15s;background:none;border:none;font-family:inherit}
#fntv-wh-topbtns .wh-close:hover{color:#f5f5f7}
#fntv-wh-topbtns.light .wh-close{color:#6e6e73}
#fntv-wh-topbtns.light .wh-close:hover{color:#1d1d1f}
#fntv-wh-topbtns .wh-sync{padding:9px 16px;border-radius:22px;font-size:14px;font-weight:600;cursor:pointer;
  background:rgba(41,151,255,.12) !important;border:1px solid #2997ff !important;color:#2997ff !important;white-space:nowrap;transition:.15s;font-family:inherit}
#fntv-wh-topbtns .wh-sync:hover{background:#2997ff !important;color:#fff !important}
#fntv-wh-topbtns.light .wh-sync{background:rgba(0,113,227,.1) !important;border-color:#0071e3 !important;color:#0071e3 !important}
#fntv-wh-topbtns.light .wh-sync:hover{background:#0071e3 !important;color:#fff !important}
#fntv-wh-topbtns .wh-sync.busy{opacity:.6;pointer-events:none}
/* \u9AA8\u67B6\u5C4F\uFF1A\u62C9\u53D6\u98DE\u725B+TMDB \u6570\u636E\u671F\u95F4\u5728\u6D77\u62A5\u5899\u5360\u4F4D\uFF0C\u907F\u514D\u7A7A\u767D\u95EA\u70C1 */
#${PANEL_ID2} .wh-skel{position:relative;flex:none;width:100%;aspect-ratio:2/3;height:auto;border-radius:var(--wh-radius);
  overflow:hidden;background:var(--wh-card-bg)}
#${PANEL_ID2} .wh-skel::after{content:'';position:absolute;inset:0;
  background:linear-gradient(90deg,transparent 0%,rgba(255,255,255,.08) 50%,transparent 100%);
  transform:translateX(-100%);animation:wh-shimmer 1.2s infinite}
#${PANEL_ID2}.light .wh-skel::after{background:linear-gradient(90deg,transparent 0%,rgba(0,0,0,.06) 50%,transparent 100%)}
@keyframes wh-shimmer{100%{transform:translateX(100%)}}

#${PANEL_ID2} .wh-section{margin-top:20px;padding:0 40px}
#${PANEL_ID2} .wh-section-head{display:flex;align-items:baseline;justify-content:space-between;margin-bottom:16px}
#${PANEL_ID2} .wh-section-title{font-size:22px;font-weight:600}
#${PANEL_ID2} .wh-section-hint{font-size:12px;color:var(--wh-text3)}

/* \u9876\u90E8\u4E24\u680F\u5E03\u5C40\uFF1A\u5DE6\u4FA7\u7EDF\u8BA1\u5927\u76D2\u5B50 / \u53F3\u4FA7\u70ED\u529B\u56FE\u76D2\u5B50\uFF0C\u5404\u5360\u4E00\u534A\uFF0C\u7B49\u9AD8 */
#${PANEL_ID2} .wh-chart-split{display:grid;grid-template-columns:1fr 1fr;gap:16px;align-items:stretch;margin-top:40px}
/* \u5DE6\u4FA7\u7EDF\u8BA1\u76D2\u5B50\uFF08\u5305\u542B\u89C2\u5F71\u6D3B\u8DC3\u5EA6\u6807\u9898 + \u5E93\u5B58\u7EDF\u8BA1 + \u8D8B\u52BF + 4 \u6570\u5B57\uFF09 */
/* [lc-1013] \u73BB\u7483\u5361\u7247\u6750\u8D28\uFF08\u4E0E lc-1012 \u4E91\u6BCD\u589E\u5F3A\u540C\u4E00\u914D\u65B9\uFF09\uFF1Atint \u5361\u73BB\u7483 + \u5149\u6CFD\u6E10\u53D8 +
   \u539A\u5EA6\u73AF/\u9876\u7F18\u9AD8\u5149/\u5927\u8F6F\u9634\u5F71\u4E09\u5C42 box-shadow\uFF0C\u5F03 1px \u5B9E\u7EBF\u8FB9\u6846\uFF1B\u81EA\u8EAB\u518D blur \u4E00\u5C42(\u53E0\u5728\u9762\u677F\u73BB\u7483\u4E0A) */
#${PANEL_ID2} .wh-stats-panel{
  background:linear-gradient(165deg,rgba(255,255,255,var(--wh-sheen1)),rgba(255,255,255,var(--wh-sheen2))),var(--wh-card-glass)!important;
  backdrop-filter:blur(26px) saturate(150%)!important;-webkit-backdrop-filter:blur(26px) saturate(150%)!important;
  border:none!important;
  box-shadow:inset 0 0 0 1px var(--wh-ring),inset 0 1px 0 var(--wh-hi),0 16px 40px -8px rgba(0,0,0,var(--wh-glass-shadow))!important;
  border-radius:22px;padding:24px;display:flex;flex-direction:column;justify-content:center;gap:18px;min-width:0}
#${PANEL_ID2} .wh-stats-title{font-size:22px;font-weight:700;color:var(--wh-text);letter-spacing:.3px;
  display:flex;align-items:center;gap:10px}
#${PANEL_ID2} .wh-stats-title::before{content:'';display:inline-block;width:8px;height:8px;border-radius:50%;
  background:var(--wh-accent)}
#${PANEL_ID2} .wh-stats-hero{display:flex;flex-direction:column;gap:8px}
#${PANEL_ID2} .wh-stats-sub{font-size:13px;color:var(--wh-text2);line-height:1.7;word-break:break-word}
/* \u7EDF\u8BA1\u6570\u5B57\uFF1A\u5355\u6761\u6A2A\u884C 4 \u7B49\u5206\uFF0C\u5DE6\u4FA7 accent \u7AD6\u6761\u951A\u70B9 + \u5927\u6570\u5B57 + \u5355\u4F4D + \u77ED\u6807\u7B7E */
#${PANEL_ID2} .wh-stat-row{display:grid;grid-template-columns:repeat(4,1fr);gap:8px 10px;min-width:0}
#${PANEL_ID2} .wh-stat-row > div{display:flex;flex-direction:column;align-items:flex-start;justify-content:center;
  gap:5px;position:relative;padding-left:12px;min-width:0}
#${PANEL_ID2} .wh-stat-row > div::before{content:'';position:absolute;left:0;top:3px;bottom:3px;width:3px;
  border-radius:2px;background:var(--wh-accent);opacity:.5}
#${PANEL_ID2} .wh-stat-row .n{display:flex;align-items:baseline;gap:2px;line-height:1}
#${PANEL_ID2} .wh-stat-row b{font-size:27px;font-weight:700;font-variant-numeric:tabular-nums;letter-spacing:.3px;color:var(--wh-text)}
#${PANEL_ID2} .wh-stat-row .u{font-size:12px;font-style:normal;font-weight:600;color:var(--wh-text3)}
#${PANEL_ID2} .wh-stat-row .l{font-size:11px;color:var(--wh-text2);white-space:nowrap;overflow:hidden;text-overflow:ellipsis;max-width:100%}
/* \u53F3\u4FA7\u70ED\u529B\u56FE\u76D2\u5B50\uFF08\u5BF9\u79F0\u73BB\u7483\u6750\u8D28\uFF0C\u540C .wh-stats-panel\uFF09 */
#${PANEL_ID2} .wh-chart-wrap{position:relative;min-width:0;align-self:stretch;
  background:linear-gradient(165deg,rgba(255,255,255,var(--wh-sheen1)),rgba(255,255,255,var(--wh-sheen2))),var(--wh-card-glass)!important;
  backdrop-filter:blur(26px) saturate(150%)!important;-webkit-backdrop-filter:blur(26px) saturate(150%)!important;
  border:none!important;
  box-shadow:inset 0 0 0 1px var(--wh-ring),inset 0 1px 0 var(--wh-hi),0 16px 40px -8px rgba(0,0,0,var(--wh-glass-shadow))!important;
  border-radius:22px;
  padding:24px 26px;display:flex;flex-direction:column;justify-content:flex-start}
/* GitHub \u98CE\u683C\u89C2\u5F71\u6D3B\u8DC3\u5EA6\u8D21\u732E\u70ED\u529B\u56FE\uFF1A\u5217=\u5468\u3001\u884C=\u661F\u671F\uFF0C\u989C\u8272\u6DF1\u6D45=\u5F53\u5929\u89C2\u770B\u4F5C\u54C1\u6570 */
#${PANEL_ID2} .wh-heat{margin-top:0}
#${PANEL_ID2} .wh-heat-head{display:flex;align-items:flex-start;justify-content:space-between;gap:16px;flex-wrap:wrap;margin-bottom:14px}
#${PANEL_ID2} .wh-heat-title-wrap{display:flex;flex-direction:column;gap:4px;min-width:0}
#${PANEL_ID2} .wh-heat-total{font-size:13px;color:var(--wh-text2)}
#${PANEL_ID2} .wh-heat-total b{color:var(--wh-text);font-weight:700;font-variant-numeric:tabular-nums}
#${PANEL_ID2} .wh-heat-range-label{font-size:11px;color:var(--wh-text3);font-variant-numeric:tabular-nums;letter-spacing:.2px}
#${PANEL_ID2} .wh-heat-tools{display:flex;align-items:center;gap:14px;flex-wrap:wrap;flex:none}
#${PANEL_ID2} .wh-heat-range{display:inline-flex;background:var(--wh-surface2);border:1px solid var(--wh-line);
  border-radius:9px;padding:2px;gap:2px}
#${PANEL_ID2} .wh-range-btn{border:none;background:transparent;color:var(--wh-text2);font-size:12px;font-weight:600;
  padding:4px 11px;border-radius:7px;cursor:pointer;transition:background .15s,color .15s;font-family:inherit;line-height:1.4}
#${PANEL_ID2} .wh-range-btn:hover{color:var(--wh-text)}
#${PANEL_ID2} .wh-range-btn.active{background:var(--wh-accent);color:#fff}
#${PANEL_ID2} .wh-heat-legend{display:flex;align-items:center;gap:4px;font-size:11px;color:var(--wh-text3);flex:none}
#${PANEL_ID2} .wh-heat-legend .wh-cell{width:12px;height:12px;border-radius:3px}
#${PANEL_ID2} .wh-heat-body{display:flex;gap:10px;align-items:flex-start;min-height:136px}
#${PANEL_ID2} .wh-heat-body.is-h{justify-content:center}
#${PANEL_ID2} .wh-heat-days{display:grid;grid-template-rows:repeat(7,var(--wh-cell,12px));gap:var(--wh-gap,4px);font-size:10px;color:var(--wh-text3);flex:none;margin-top:22px}
#${PANEL_ID2} .wh-heat-days span{line-height:var(--wh-cell,12px);height:var(--wh-cell,12px);visibility:hidden}
#${PANEL_ID2} .wh-heat-days span.show{visibility:visible}
#${PANEL_ID2} .wh-heat-scroll{overflow-x:auto;flex:1;padding-bottom:6px;display:flex}
#${PANEL_ID2} .wh-heat-inner{display:flex;flex-direction:column;margin:0 auto;min-width:max-content}
#${PANEL_ID2} .wh-heat-months{position:relative;height:16px;margin-bottom:6px;width:100%;white-space:nowrap;overflow:hidden}
#${PANEL_ID2} .wh-heat-month{position:absolute;top:0;left:0;font-size:10px;color:var(--wh-text3);white-space:nowrap;padding-right:8px}
#${PANEL_ID2} .wh-heat-cols{display:flex;gap:var(--wh-gap,4px)}
#${PANEL_ID2} .wh-heat-week{display:grid;grid-template-rows:repeat(7,var(--wh-cell,12px));gap:var(--wh-gap,4px)}
/* \u6A2A\u6392\u6A21\u5F0F\uFF08\u5468/\u6708\uFF09\uFF1A\u9876\u90E8\u661F\u671F\u6807\u7B7E + 7 \u5217\u7F51\u683C\uFF08\u884C=\u5468\uFF09 */
#${PANEL_ID2} .wh-heat-hdays{display:grid;grid-template-columns:repeat(7,var(--wh-cell,12px));gap:var(--wh-gap,4px);
  font-size:10px;color:var(--wh-text3);margin-bottom:5px}
#${PANEL_ID2} .wh-heat-hdays span{text-align:center;line-height:1}
#${PANEL_ID2} .wh-heat-hgrid{display:grid;grid-template-columns:repeat(7,var(--wh-cell,12px));grid-auto-rows:var(--wh-cell,12px);gap:var(--wh-gap,4px)}
#${PANEL_ID2} .wh-cell{width:var(--wh-cell,12px);height:var(--wh-cell,12px);border-radius:3px;background:var(--wh-hm-0);
  box-shadow:inset 0 0 0 1px var(--wh-cell-border);
  cursor:pointer;flex-shrink:0;position:relative;
  transition:transform .15s ease, box-shadow .15s ease, filter .15s ease}
#${PANEL_ID2} .wh-cell.l1{background:linear-gradient(135deg,var(--wh-hm-1a),var(--wh-hm-1))}
#${PANEL_ID2} .wh-cell.l2{background:linear-gradient(135deg,var(--wh-hm-2a),var(--wh-hm-2))}
#${PANEL_ID2} .wh-cell.l3{background:linear-gradient(135deg,var(--wh-hm-3a),var(--wh-hm-3))}
#${PANEL_ID2} .wh-cell.l4{background:linear-gradient(135deg,var(--wh-hm-4a),var(--wh-hm-4))}
/* \u672A\u6765\u65E5\u671F\uFF1A\u4E0E\u7A7A\u683C\u540C\u8272\u4F46\u66F4\u6DE1\uFF0C\u6E05\u6670\u53EF\u8FA8\u4F46\u4E0D\u54CD\u5E94 hover/tooltip */
#${PANEL_ID2} .wh-cell.future{background:var(--wh-hm-0);cursor:default;opacity:.5}
#${PANEL_ID2} .wh-cell:hover{transform:scale(1.28);box-shadow:0 3px 10px rgba(0,0,0,.45);z-index:5}
#${PANEL_ID2} .wh-cell.future:hover{transform:none;box-shadow:none}
#${PANEL_ID2} .wh-chart-tip{position:absolute;transform:translate(-50%,-100%);background:var(--wh-tip);
  border:1px solid var(--wh-line);padding:7px 11px;border-radius:10px;font-size:12px;pointer-events:none;
  opacity:0;transition:.12s;white-space:nowrap;z-index:20}
#${PANEL_ID2} .wh-chart-tip.show{opacity:1}
#${PANEL_ID2} .wh-chart-tip b{color:var(--wh-accent)}

/* \u5F71\u89C6\u6E05\u5355\uFF1A\u5DF2\u770B\u5B8C / \u5728\u89C2\u770B \u53CC\u680F\u7B49\u5BBD\u62C6\u5206\uFF08\u5404\u5360\u4E00\u534A\u7A7A\u95F4\uFF09\u3002
   \u6BCF\u5217\u5185\u90E8\u7531"\u6A2A\u5411\u6EDA\u52A8\u6761"\u6539\u4E3A\u81EA\u9002\u5E94\u6362\u884C\u7F51\u683C\uFF1A\u6D77\u62A5\u968F\u5217\u5BBD\u7B49\u6BD4\u7F29\u653E\u3001\u591A\u884C\u81EA\u52A8\u6362\u884C\uFF0C
   \u6574\u4E2A\u9762\u677F\u53EA\u8D70\u7EB5\u5411\u6EDA\u52A8\uFF08\u5355\u4E00\u6EDA\u52A8\u8F74\uFF0C\u89C4\u907F\u5D4C\u5957\u6A2A\u5411\u6EDA\u52A8\u7684\u4F53\u9A8C\u95EE\u9898\uFF09\u3002 */
#${PANEL_ID2} .wh-grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(150px,1fr));
  gap:16px 14px;padding:4px 4px 10px;align-content:start}
/* \u5F71\u89C6\u6E05\u5355\uFF1A\u5DF2\u770B\u5B8C / \u5728\u89C2\u770B \u53CC\u680F\u7B49\u5BBD\u62C6\u5206\uFF08\u5404\u5360\u4E00\u534A\u7A7A\u95F4\uFF09 */
#${PANEL_ID2} .wh-split{display:flex;gap:26px}
#${PANEL_ID2} .wh-col{flex:1 1 0;min-width:0;display:flex;flex-direction:column}
#${PANEL_ID2} .wh-col-head{display:flex;align-items:center;gap:10px;margin-bottom:14px;padding-left:4px}
#${PANEL_ID2} .wh-col-title{font-size:18px;font-weight:700;display:flex;align-items:center;gap:8px}
#${PANEL_ID2} .wh-col-title::before{content:'';width:8px;height:8px;border-radius:3px;flex:none}
#${PANEL_ID2} .wh-col.done .wh-col-title::before{background:#34c759}
#${PANEL_ID2} .wh-col.watching .wh-col-title::before{background:#ff9f0a}
#${PANEL_ID2} .wh-col-count{font-size:12px;color:var(--wh-text3);background:var(--wh-surface);border:1px solid var(--wh-line);padding:2px 10px;border-radius:11px}
#${PANEL_ID2} .wh-col-empty{grid-column:1/-1;min-height:200px;flex:1;display:flex;align-items:center;justify-content:center;
  color:var(--wh-text3);font-size:13px;text-align:center;background:var(--wh-surface);
  border:1px dashed var(--wh-line);border-radius:14px;margin:4px}
@media (max-width:900px){#${PANEL_ID2} .wh-split{flex-direction:column}}
#${PANEL_ID2} .wh-card{position:relative;flex:none;border-radius:var(--wh-radius);overflow:hidden;cursor:pointer;
  background:var(--wh-card-bg);transition:transform .22s cubic-bezier(.2,.8,.2,1),box-shadow .22s;outline:none}
#${PANEL_ID2} .wh-card.poster{width:100%;aspect-ratio:2/3;height:auto}
#${PANEL_ID2} .wh-card:hover{transform:translateY(-4px);box-shadow:0 14px 30px rgba(0,0,0,.55)}
#${PANEL_ID2} .wh-card .art{position:absolute;inset:0}
#${PANEL_ID2} .wh-card .scrim{position:absolute;inset:0;background:linear-gradient(to top,rgba(0,0,0,.85) 6%,rgba(0,0,0,0) 50%)}
#${PANEL_ID2} .wh-card .meta{position:absolute;left:13px;right:13px;bottom:11px}
#${PANEL_ID2} .wh-card .name{font-size:15px;font-weight:600;line-height:1.25;color:#fff;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
#${PANEL_ID2} .wh-card .sub{font-size:12px;color:rgba(255,255,255,.75);margin-top:3px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
#${PANEL_ID2} .wh-card .stars{display:flex;gap:2px;margin-bottom:6px}
#${PANEL_ID2} .wh-card .stars svg{width:13px;height:13px;fill:#ffd60a}
#${PANEL_ID2} .wh-card .stars svg.off{fill:var(--wh-star-empty)}
#${PANEL_ID2} .wh-card .pbar{position:absolute;left:13px;right:13px;bottom:0;height:4px;border-radius:2px;background:rgba(255,255,255,.22)}
#${PANEL_ID2} .wh-card .pfill{height:100%;border-radius:2px;background:var(--wh-accent)}
#${PANEL_ID2} .wh-card .badge{position:absolute;top:10px;left:10px;font-size:11px;font-weight:600;padding:3px 8px;
  border-radius:8px;background:rgba(0,0,0,.55);backdrop-filter:blur(6px);color:#fff;border:1px solid rgba(255,255,255,.15)}
#${PANEL_ID2} .wh-card .badge.via{top:10px;left:auto;right:10px;background:rgba(10,132,255,.28);border-color:rgba(10,132,255,.6);color:#7fd0ff}
#${PANEL_ID2} .wh-card .badge.air.ended{background:rgba(48,209,88,.22);border-color:rgba(48,209,88,.6);color:#5be584}
#${PANEL_ID2} .wh-card .badge.air.ongoing{background:rgba(255,149,0,.22);border-color:rgba(255,149,0,.6);color:#ffb340}
#${PANEL_ID2} .wh-card .badge.air.air-btn{cursor:pointer;user-select:none}
#${PANEL_ID2} .wh-card .badge.air.air-btn:hover{filter:brightness(1.18)}
#${PANEL_ID2} .wh-card .badge.air.air-btn.ov{box-shadow:0 0 0 1px rgba(255,255,255,.5) inset}
#${PANEL_ID2} .wh-card .badge.air.air-empty{background:rgba(255,255,255,.08);border:1px dashed rgba(255,255,255,.4);color:rgba(255,255,255,.65);opacity:.72;font-weight:500}
.wh-air-menu{position:fixed;min-width:132px;background:rgba(22,22,28,.88);backdrop-filter:blur(22px) saturate(150%);-webkit-backdrop-filter:blur(22px) saturate(150%);border:1px solid rgba(255,255,255,.1);border-radius:12px;padding:5px;box-shadow:0 14px 34px rgba(0,0,0,.55);font-size:13px;color:#fff;font-family:inherit}
.wh-air-menu .wh-air-opt{padding:7px 12px;border-radius:8px;cursor:pointer;display:flex;align-items:center;gap:9px}
.wh-air-menu .wh-air-opt:hover{background:rgba(255,255,255,.1)}
.wh-air-menu .wh-air-opt.sel{background:rgba(41,151,255,.2)}
.wh-air-menu .wh-air-opt .dot{width:8px;height:8px;border-radius:50%;background:#888;flex:none}
.wh-air-menu .wh-air-opt.ended .dot{background:#5be584}
.wh-air-menu .wh-air-opt.ongoing .dot{background:#ffb340}
.wh-air-menu .wh-air-clear{margin-top:4px;padding:7px 12px;border-top:1px solid rgba(255,255,255,.1);color:rgba(255,255,255,.6);cursor:pointer;font-size:12px}
.wh-air-menu .wh-air-clear:hover{color:#fff}
#${PANEL_ID2} .wh-card.focused{transform:scale(1.09);transform-origin:center bottom;
  box-shadow:0 0 0 3px var(--wh-accent),0 26px 50px rgba(0,0,0,.6),0 0 38px rgba(41,151,255,.35);z-index:3}

#${PANEL_ID2} .wh-detail-overlay{position:absolute;inset:0;background:rgba(0,0,0,.65);backdrop-filter:blur(12px);
  display:none;align-items:center;justify-content:center;z-index:50}
#${PANEL_ID2} .wh-detail-overlay.show{display:flex}
#${PANEL_ID2} .wh-detail{width:1000px;max-width:94vw;height:82vh;max-height:82vh;overflow:hidden;
  /* [lc-1013] \u8BE6\u60C5\u5F39\u7A97\u73BB\u7483\u5316\uFF1Atint \u534A\u900F(--wh-detail) + \u5149\u6CFD\u6E10\u53D8 + backdrop blur\uFF0C
     \u539A\u5EA6\u73AF/\u9876\u7F18\u9AD8\u5149\u8D70 box-shadow\uFF0C\u5F39\u7A97\u540E\u65B9\u662F\u8BE6\u60C5\u906E\u7F69(\u81EA\u5E26 rgba(0,0,0,.65)+blur(12px)) */
  background:linear-gradient(165deg,rgba(255,255,255,var(--wh-sheen1)),rgba(255,255,255,var(--wh-sheen2))),var(--wh-detail)!important;
  backdrop-filter:blur(36px) saturate(150%)!important;-webkit-backdrop-filter:blur(36px) saturate(150%)!important;
  border:none!important;border-radius:24px;
  display:grid;grid-template-columns:6fr 4fr;align-items:stretch;
  box-shadow:0 40px 100px rgba(0,0,0,.55),inset 0 0 0 1px var(--wh-ring),inset 0 1px 0 var(--wh-hi)!important}
#${PANEL_ID2} .wh-detail .hero{position:relative;height:100%;background:transparent;
  border-radius:24px 0 0 24px;overflow:hidden}
/* \u6D77\u62A5\u7528 <img> + object-fit:cover\uFF1A\u6D4F\u89C8\u5668\u539F\u751F\u7B49\u6BD4\u88C1\u5207\uFF0C\u65E0\u62C9\u4F38\u3001\u65E0\u9ED1\u8FB9\uFF08\u4F18\u4E8E CSS background-size\uFF09 */
#${PANEL_ID2} .wh-detail .hero .poster{position:absolute;inset:0;
  width:100%;height:100%;object-fit:cover;object-position:center;display:block}
#${PANEL_ID2} .wh-detail .hero .scrim{position:absolute;inset:0;
  background:linear-gradient(to top,rgba(16,16,21,.92) 0%,rgba(0,0,0,0) 55%);
  pointer-events:none}
#${PANEL_ID2}.light .wh-detail .hero .scrim{background:transparent} /* \u7528\u6237\u8981\u6C42\uFF1A\u5220\u9664\u6D45\u8272\u6A21\u5F0F\u6D77\u62A5\u5E95\u90E8\u767D\u8272\u8F89\u5149\u6E10\u53D8 */
#${PANEL_ID2} .wh-detail .body{padding:28px 32px;overflow-y:auto;height:100%;
  background:transparent}
#${PANEL_ID2} .wh-detail .d-name{font-size:25px;font-weight:700;line-height:1.25}
#${PANEL_ID2} .wh-detail .d-meta{font-size:13px;color:var(--wh-text2);margin-top:8px;display:flex;gap:10px;flex-wrap:wrap;align-items:center}
#${PANEL_ID2} .wh-detail .fn-badge{font-size:11px;padding:3px 9px;border-radius:8px;background:rgba(41,151,255,.16);color:var(--wh-accent);border:1px solid rgba(41,151,255,.3)}
#${PANEL_ID2} .wh-detail .chips{display:flex;gap:7px;flex-wrap:wrap;margin-top:12px}
#${PANEL_ID2} .wh-detail .chip{font-size:12px;padding:4px 11px;border-radius:14px;background:var(--wh-surface2);color:var(--wh-text)}
#${PANEL_ID2} .wh-detail .wh-ratings{display:flex;gap:12px;flex-wrap:wrap;margin-top:14px}
#${PANEL_ID2} .wh-detail .wh-rating{flex:1 1 130px;min-width:130px;background:var(--wh-surface2);border:1px solid var(--wh-line);
  border-radius:14px;padding:12px 14px;display:flex;flex-direction:column;gap:3px}
#${PANEL_ID2} .wh-detail .wh-rating .rl{font-size:12px;color:var(--wh-text3);letter-spacing:.5px}
#${PANEL_ID2} .wh-detail .wh-rating .rs{font-size:24px;font-weight:700;color:#ffcc00;
  font-variant-numeric:tabular-nums;line-height:1.2}
#${PANEL_ID2} .wh-detail .wh-rating .rc{font-size:11px;color:var(--wh-text3)}
#${PANEL_ID2} .wh-detail .overview{margin-top:12px;font-size:13px;line-height:1.7;color:var(--wh-text2)}
#${PANEL_ID2} .wh-detail .cast{margin-top:10px;font-size:12px;color:var(--wh-text3)}
#${PANEL_ID2} .wh-divider{height:1px;background:var(--wh-line);margin:20px 0}
#${PANEL_ID2} .wh-mylabel{font-size:13px;color:var(--wh-text3);margin-bottom:10px;display:flex;align-items:center;gap:8px}
#${PANEL_ID2} .wh-rate{display:flex;gap:8px;cursor:pointer;user-select:none}
#${PANEL_ID2} .wh-rate svg{width:34px;height:34px;fill:var(--wh-star-empty);
  transition:transform .12s ease,fill .12s ease;transform-origin:center;transform-box:fill-box}
#${PANEL_ID2} .wh-rate svg.on{fill:url(#fntv-wh-gold)}
#${PANEL_ID2} .wh-rate svg:hover{transform:scale(1.18)}
#${PANEL_ID2} .wh-review{width:100%;margin-top:12px;background:var(--wh-surface);border:1px solid var(--wh-line);
  border-radius:14px;padding:12px 14px;color:var(--wh-text);font-size:13px;font-family:inherit;resize:vertical;min-height:80px;outline:none}
#${PANEL_ID2} .wh-review:focus{border-color:var(--wh-accent)}
#${PANEL_ID2} .wh-actions{display:flex;gap:10px;margin-top:14px}
#${PANEL_ID2} .wh-btn{border:none;padding:11px 20px;border-radius:13px;font-size:14px;font-weight:600;cursor:pointer}
#${PANEL_ID2} .wh-btn.primary{background:var(--wh-accent);color:#fff}
#${PANEL_ID2} .wh-btn.ghost{background:var(--wh-surface2);color:var(--wh-text)}
#${PANEL_ID2} .wh-sessions{margin-top:8px}
#${PANEL_ID2} .wh-sessions h4{font-size:13px;color:var(--wh-text3);font-weight:500;margin-bottom:10px}
#${PANEL_ID2} .wh-sess{display:flex;justify-content:space-between;font-size:13px;color:var(--wh-text2);
  padding:6px 0;border-bottom:1px solid var(--wh-line)}
#${PANEL_ID2} .wh-sess .pos{color:var(--wh-text)}
#${PANEL_ID2} .wh-toast{position:absolute;bottom:30px;left:50%;transform:translateX(-50%) translateY(20px);
  background:var(--wh-tip);border:1px solid var(--wh-line);backdrop-filter:blur(20px) saturate(150%);-webkit-backdrop-filter:blur(20px) saturate(150%);
  padding:12px 22px;border-radius:14px;font-size:14px;
  opacity:0;transition:.25s;z-index:80;pointer-events:none}
#${PANEL_ID2} .wh-toast.show{opacity:1;transform:translateX(-50%) translateY(0)}
#${PANEL_ID2} .wh-sample{font-size:11px;color:var(--wh-text3);margin-top:8px}
`;
  function buildPanel2() {
    if (panelBuilt) return;
    const style = document.createElement("style");
    style.id = "fntv-wh-style";
    style.textContent = WH_CSS;
    (document.head || document.documentElement).appendChild(style);
    const root = document.createElement("div");
    root.id = PANEL_ID2;
    root.innerHTML = `
      <!-- \u9876\u90E8\u680F\uFF1A\u4EC5\u5DE6\u534A\u6807\u9898\u533A\uFF1B\u6253\u5F00\u8BE6\u60C5(wh-detail-open)\u65F6\u9690\u85CF\uFF0C\u907F\u514D\u6D6E\u5728\u8BE6\u60C5\u9875\u4E0A\u906E\u6321 -->
      <div class="wh-topbar">
        <div class="wh-tb-left">
          <div class="wh-title">Fntv-Plus \xB7 \u89C2\u5F71\u8BB0\u5F55</div>
        </div>
      </div>

      <div class="wh-main">
        <section class="wh-section">
          <!-- \u5DE6\u53F3\u5404\u534A\uFF1A\u5DE6\u4FA7=\u7EDF\u8BA1\u5927\u76D2\u5B50\uFF08\u89C2\u5F71\u6D3B\u8DC3\u5EA6+subtitle \u5E93\u5B58\u7EDF\u8BA1+\u8D8B\u52BF+4 \u6570\u5B57\uFF09\uFF0C\u53F3\u4FA7=\u89C2\u5F71\u6D3B\u8DC3\u5EA6\u70ED\u529B\u56FE\u76D2\u5B50 -->
          <div class="wh-chart-split">
            <div class="wh-stats-panel">
              <div class="wh-stats-hero">
                <div class="wh-stats-title">\u89C2\u5F71\u6D3B\u8DC3\u5EA6</div>
                <div class="wh-stats-sub" id="wh-sub"></div>
              </div>
              <div class="wh-stat-row">
                <div><div class="n"><b id="wh-stat-days">0</b><i class="u">\u5929</i></div><span class="l">\u8FD130\u5929</span></div>
                <div><div class="n"><b id="wh-stat-month">0</b><i class="u">\u90E8</i></div><span class="l">\u672C\u6708</span></div>
                <div><div class="n"><b id="wh-stat-total">0</b><i class="u">h</i></div><span class="l">\u7D2F\u8BA1\u65F6\u957F</span></div>
                <div><div class="n"><b id="wh-stat-rate">0</b><i class="u">%</i></div><span class="l">\u770B\u5B8C\u7387</span></div>
              </div>
            </div>
            <div class="wh-chart-wrap" id="wh-chart-wrap">
              <div class="wh-heat" id="wh-heat"></div>
              <div class="wh-chart-tip" id="wh-chart-tip"></div>
            </div>
          </div>
        </section>

        <section class="wh-section">
          <div class="wh-section-head">
            <div class="wh-section-title">\u5F71\u89C6\u6E05\u5355</div>
            <div class="wh-section-hint">\u70B9\u51FB\u67E5\u770B\u8BE6\u60C5\u5E76\u8BC4\u5206</div>
          </div>
          <div class="wh-split">
            <div class="wh-col done">
              <div class="wh-col-head">
                <span class="wh-col-title">\u5DF2\u770B\u5B8C</span>
                <span class="wh-col-count" id="wh-done-count">0</span>
              </div>
              <div class="wh-grid" id="wh-row-done"></div>
            </div>
            <div class="wh-col watching">
              <div class="wh-col-head">
                <span class="wh-col-title">\u5728\u89C2\u770B</span>
                <span class="wh-col-count" id="wh-partial-count">0</span>
              </div>
              <div class="wh-grid" id="wh-row-partial"></div>
            </div>
          </div>
          <div class="wh-sample">* \u5F53\u524D\u4E3A\u793A\u4F8B\u6570\u636E\uFF1B\u70B9\u51FB\u300C\u7ACB\u5373\u540C\u6B65\u300D\u53EF\u62C9\u53D6\u771F\u5B9E\u5DF2\u89C2\u770B\u8BB0\u5F55</div>
        </section>
      </div>

      <div class="wh-detail-overlay" id="wh-detail">
        <div class="wh-detail">
          <div class="hero">
            <img class="poster" id="wh-d-poster" alt="" />
            <div class="scrim"></div>
          </div>
          <div class="body">
            <div class="d-name" id="wh-d-name"></div>
            <div class="d-meta">
              <span id="wh-d-year"></span>
              <span class="fn-badge">\u6570\u636E\u6765\u81EA\u98DE\u725B\u5F71\u89C6</span>
            </div>
            <div class="chips" id="wh-d-chips"></div>
            <div class="wh-ratings" id="wh-d-ratings"></div>
            <div class="overview" id="wh-d-overview"></div>
            <div class="cast" id="wh-d-cast"></div>
            <div class="wh-divider"></div>
            <div class="wh-mylabel">\u6211\u7684\u8BC4\u5206</div>
            <div class="wh-rate" id="wh-d-rate">
              <svg class="star" data-v="1" viewBox="0 0 24 24"><path d="${STAR_PATH}"/></svg>
              <svg class="star" data-v="2" viewBox="0 0 24 24"><path d="${STAR_PATH}"/></svg>
              <svg class="star" data-v="3" viewBox="0 0 24 24"><path d="${STAR_PATH}"/></svg>
              <svg class="star" data-v="4" viewBox="0 0 24 24"><path d="${STAR_PATH}"/></svg>
              <svg class="star" data-v="5" viewBox="0 0 24 24"><path d="${STAR_PATH}"/></svg>
            </div>
            <div class="wh-mylabel" style="margin-top:16px">\u6211\u7684\u8BC4\u8BED</div>
            <textarea class="wh-review" id="wh-d-review" placeholder="\u5199\u4E0B\u4F60\u5BF9\u8FD9\u90E8\u5267\u7684\u770B\u6CD5\u2026"></textarea>
            <div class="wh-actions">
              <button class="wh-btn primary" id="wh-d-save">\u4FDD\u5B58\u6211\u7684\u8BC4\u4EF7</button>
              <button class="wh-btn ghost" id="wh-d-view">\u67E5\u770B\u8BE6\u60C5</button>
            </div>
            <div class="wh-divider"></div>
            <div class="wh-sessions">
              <h4>\u64AD\u653E\u8BB0\u5F55</h4>
              <div id="wh-d-sessions"></div>
            </div>
          </div>
        </div>
      </div>

      <div class="wh-toast" id="wh-toast"></div>
      <svg width="0" height="0" style="position:absolute" aria-hidden="true"><defs>
        <linearGradient id="fntv-wh-gold" x1="0" y1="0" x2="1" y2="1">
          <stop offset="0" stop-color="#ffe27a"/><stop offset="1" stop-color="#ffb300"/>
        </linearGradient>
      </defs></svg>
    `;
    document.body.appendChild(root);
    panelBuilt = true;
    root.setAttribute("data-fntv-glass-exclude", "");
    root.querySelectorAll("*").forEach((e) => e.setAttribute("data-fntv-glass-exclude", ""));
    root.style.setProperty("background", "#1c1c1e", "important");
    root.style.setProperty("background-color", "#1c1c1e", "important");
    root.style.setProperty("backdrop-filter", "none", "important");
    root.style.setProperty("-webkit-backdrop-filter", "none", "important");
    const detailOverlay = root.querySelector("#wh-detail");
    if (detailOverlay) {
      detailOverlay.addEventListener("click", (e) => {
        if (e.target.id === "wh-detail") closeDetail();
      });
    }
    const rate = $("wh-d-rate");
    rate.querySelectorAll(".star").forEach((s) => {
      s.addEventListener("click", () => {
        curRating = parseInt(s.dataset.v || "0", 10);
        renderStars(curRating);
      });
      s.addEventListener("mouseenter", () => renderStars(parseInt(s.dataset.v || "0", 10)));
    });
    rate.addEventListener("mouseleave", () => renderStars(curRating));
    $("wh-d-save").addEventListener("click", () => {
      const it = curData[curIdx];
      it.myRating = curRating;
      it.myReview = ($("wh-d-review").value || "").trim();
      _ratingCache.set(it.guid || it.name, { r: it.myRating, rv: it.myReview });
      saveRatings();
      renderWall();
      toast("\u5DF2\u4FDD\u5B58\u4F60\u7684\u8BC4\u4EF7");
    });
    const dView = $("wh-d-view");
    if (dView) dView.addEventListener("click", () => {
      const it = curData[curIdx];
      if (it && it.guid) {
        closePanel();
        viewItemInFnos(it);
      }
    });
    document.addEventListener("keydown", (e) => {
      if (e.key !== "Escape") return;
      const detail = $("wh-detail");
      if (detail && detail.classList.contains("show")) {
        closeDetail();
        return;
      }
      if ($(PANEL_ID2) && $(PANEL_ID2).classList.contains("show")) closePanel();
    });
  }
  function renderStars(r) {
    const rate = $("wh-d-rate");
    if (!rate) return;
    rate.querySelectorAll(".star").forEach((s) => {
      const v = parseInt(s.dataset.v || "0", 10);
      s.classList.toggle("on", v <= r);
    });
  }
  function fmtVotes(v) {
    if (!v || v <= 0) return "";
    return v >= 1e4 ? (v / 1e4).toFixed(1) + "\u4E07" : String(v);
  }
  function buildSubtitleHTML(total, done, partial, activeDays, monthCount, isSample) {
    if (isSample) {
      return `<span class="wh-stat-item">\u793A\u4F8B\u6570\u636E <b>${total}</b><i>\u90E8</i></span>
            <span class="wh-stat-sep">\xB7</span>
            <span class="wh-stat-item" style="color:var(--wh-text3)">\u70B9\u51FB\u300C\u7ACB\u5373\u540C\u6B65\u300D\u62C9\u53D6\u771F\u5B9E\u8BB0\u5F55</span>`;
    }
    return `<span class="wh-stat-item"><b>${total}</b><i>\u90E8</i> \u5E93\u5B58</span>
        <span class="wh-stat-sep">\xB7</span>
        <span class="wh-stat-item"><b>${done}</b><i>\u90E8</i> \u5DF2\u770B\u5B8C</span>
        <span class="wh-stat-sep">\xB7</span>
        <span class="wh-stat-item"><b>${partial}</b><i>\u90E8</i> \u5728\u770B</span>
        <span class="wh-stat-sep">\xB7</span>
        <span class="wh-stat-item"><b>${activeDays}</b><i>\u5929</i>/30\u5929\u6D3B\u8DC3</span>
        <span class="wh-stat-sep">\xB7</span>
        <span class="wh-stat-item">\u672C\u6708 <b>${monthCount}</b><i>\u90E8</i></span>`;
  }
  function renderRatings(r) {
    const cell = (label, score, sub) => `<div class="wh-rating"><div class="rl">${label}</div><div class="rs">${score > 0 ? score.toFixed(1) : "\u6682\u65E0"}</div>` + (sub ? `<div class="rc">${sub}</div>` : "") + `</div>`;
    const tv = fmtVotes(r.tmdbVotes);
    const dv = fmtVotes(r.doubanVotes);
    let h = cell("TMDB", r.tmdb, r.tmdb > 0 ? tv ? `${tv} \u4EBA\u8BC4` : "\u98DE\u725B\u7F13\u5B58" : "");
    h += cell("\u8C46\u74E3", r.douban, r.douban > 0 ? dv ? `${dv} \u4EBA\u8BC4` : "\u5B9E\u65F6" : "");
    return h;
  }
  function filteredData() {
    if (curFilter === "\u5168\u90E8") return curData;
    return curData.filter((i) => i.type === curFilter);
  }
  var TOPBTN_ID = "fntv-wh-topbtns";
  var _winTopBound = false;
  function topBtnsBar() {
    return document.getElementById(TOPBTN_ID);
  }
  function buildTopBtns() {
    const old = document.getElementById(TOPBTN_ID);
    if (old) return old;
    const bar = document.createElement("div");
    bar.id = TOPBTN_ID;
    bar.innerHTML = `
      <button class="wh-pill active" data-f="\u5168\u90E8" type="button">\u5168\u90E8</button>
      <button class="wh-pill" data-f="\u7535\u5F71" type="button">\u7535\u5F71</button>
      <button class="wh-pill" data-f="\u5267\u96C6" type="button">\u5267\u96C6</button>
      <button class="wh-pill" data-f="\u52A8\u6F2B" type="button">\u52A8\u6F2B</button>
      <button class="wh-sync" id="wh-sync" type="button" title="\u7ACB\u5373\u4ECE\u98DE\u725B\u5F71\u89C6\u62C9\u53D6\u6700\u65B0\u89C2\u770B\u6570\u636E">\u7ACB\u5373\u540C\u6B65</button>
      <button class="wh-close" id="wh-close" type="button" title="\u5173\u95ED\uFF08Esc\uFF09">\u2715</button>
    `;
    bar.setAttribute("data-fntv-glass-exclude", "");
    bar.querySelectorAll("button").forEach((b) => {
      b.addEventListener("pointerup", (e) => {
        if (handleTopBtnAction(e)) {
          e.stopImmediatePropagation();
          e.preventDefault();
        }
      });
    });
    document.body.appendChild(bar);
    return bar;
  }
  function showTopBtns() {
    const bar = buildTopBtns();
    bar.classList.add("show");
  }
  function hideTopBtns() {
    const bar = topBtnsBar();
    if (bar) bar.classList.remove("show");
  }
  function handleTopBtnAction(e) {
    const bar = topBtnsBar();
    if (!bar || !bar.classList.contains("show")) return false;
    const tgt = e.target;
    if (!tgt || !tgt.closest("#" + TOPBTN_ID)) return false;
    const el = tgt.closest("button");
    if (!el) return true;
    try {
      console.log("[WatchHistory] \u53F3\u4E0A\u89D2\u6309\u94AE\u547D\u4E2D:", el.id || el.dataset.f || el.className);
    } catch {
    }
    if (el.dataset.selfHandled === "1") return false;
    if (el.id === "wh-close") {
      closePanel(true);
      return true;
    }
    if (el.id === "wh-sync") {
      void syncFnos();
      return true;
    }
    if (el.classList.contains("wh-pill")) {
      bar.querySelectorAll(".wh-pill").forEach((x) => x.classList.remove("active"));
      el.classList.add("active");
      curFilter = el.dataset.f || "\u5168\u90E8";
      renderWall();
      return true;
    }
    return true;
  }
  function bindWindowTopBtns() {
    if (_winTopBound) return;
    _winTopBound = true;
    try {
      console.log("[WatchHistory] lc-723 window \u6355\u83B7\u59D4\u6258\u5DF2\u6302\u8F7D(click/pointerdown/mouseup)");
    } catch {
    }
    const topAction = (e) => {
      if (handleTopBtnAction(e)) {
        e.stopImmediatePropagation();
        e.preventDefault();
        return true;
      }
      return false;
    };
    window.addEventListener("click", (e) => {
      if (topAction(e)) return;
      const root = $(PANEL_ID2);
      const tgt = e.target;
      if (!root || !tgt) return;
      if (!root.classList.contains("show")) return;
      if (!tgt.closest("#" + PANEL_ID2)) return;
      if (tgt === root || tgt.classList.contains("wh-main") || tgt.classList.contains("wh-topbar")) {
        closePanel();
        e.stopImmediatePropagation();
        e.preventDefault();
      }
    }, true);
    window.addEventListener("pointerdown", topAction, true);
    window.addEventListener("mouseup", topAction, true);
  }
  function airStatusBadge(item, mode) {
    const eff = item.airStatusOverride || item.airStatus;
    let label = "";
    let cls = "";
    if (eff) {
      const s = eff.toLowerCase();
      if (s === "ended" || s === "canceled") {
        label = "\u5DF2\u5B8C\u7ED3";
        cls = "ended";
      } else if (s === "returning series") {
        label = "\u8FDE\u8F7D\u4E2D";
        cls = "ongoing";
      }
    } else if (item.type === "\u7535\u5F71") {
      label = "\u5DF2\u5B8C\u7ED3";
      cls = "ended";
    }
    if (mode === "done" && cls === "ongoing" && !item.airStatusOverride) {
      label = "";
      cls = "";
    }
    if (label) {
      const ov = item.airStatusOverride ? " ov" : "";
      return `<div class="badge air ${cls} air-btn${ov}" data-air-btn="" role="button" tabindex="0" title="\u70B9\u51FB\u8BBE\u7F6E\u5B8C\u7ED3\u72B6\u6001">${label}</div>`;
    }
    if (item.type !== "\u7535\u5F71") {
      return `<div class="badge air air-empty air-btn" data-air-btn="" role="button" tabindex="0" title="\u70B9\u51FB\u8BBE\u7F6E\u5B8C\u7ED3\u72B6\u6001">\u8BBE\u7F6E\u72B6\u6001</div>`;
    }
    return "";
  }
  var _airMenu = null;
  function closeAirMenu() {
    if (_airMenu) {
      _airMenu.remove();
      _airMenu = null;
    }
    document.removeEventListener("click", onDocClickCloseAir, true);
  }
  function onDocClickCloseAir(e) {
    if (_airMenu && !_airMenu.contains(e.target)) closeAirMenu();
  }
  function openAirMenu(badge, item) {
    closeAirMenu();
    const k = airOverrideKey(item);
    if (!k) return;
    const rect = badge.getBoundingClientRect();
    const menu = document.createElement("div");
    menu.className = "wh-air-menu";
    const cur = item.airStatusOverride || item.airStatus || "";
    const opt = (v, label, cls) => `<div class="wh-air-opt ${cls}${cur === v ? " sel" : ""}" data-v="${v}"><span class="dot"></span>${label}</div>`;
    menu.innerHTML = opt("ended", "\u5DF2\u5B8C\u7ED3", "ended") + opt("ongoing", "\u8FDE\u8F7D\u4E2D", "ongoing") + `<div class="wh-air-clear">\u6E05\u9664\uFF08\u8DDF\u968F TMDB \u81EA\u52A8\uFF09</div>`;
    menu.style.position = "fixed";
    menu.style.left = Math.round(rect.left) + "px";
    menu.style.top = Math.round(rect.bottom + 6) + "px";
    menu.style.zIndex = "2147483647";
    document.body.appendChild(menu);
    _airMenu = menu;
    menu.addEventListener("click", (e) => {
      const t2 = e.target;
      const o = t2.closest("[data-v]");
      if (o && (o.dataset.v === "ended" || o.dataset.v === "ongoing")) setAirOverride(item, o.dataset.v);
      else if (t2.classList.contains("wh-air-clear")) setAirOverride(item, null);
      closeAirMenu();
    });
    setTimeout(() => document.addEventListener("click", onDocClickCloseAir, true), 0);
  }
  function setAirOverride(item, v) {
    const k = airOverrideKey(item);
    if (!k) return;
    if (v) _airOverride.set(k, v);
    else _airOverride.delete(k);
    item.airStatusOverride = v || void 0;
    saveAirOverride();
    renderWall();
  }
  function cardHTML(item, idx, mode) {
    const pct = Math.round(item.prog * 100);
    let sub;
    if (item.totalRuntimeMs) sub = `${item.type} \xB7 \u603B\u65F6\u957F ${fmtDur(item.totalRuntimeMs)}`;
    else if (item.last && item.last !== "\u672A\u8BB0\u5F55\u65F6\u95F4") sub = `${item.type} \xB7 ${item.last}`;
    else sub = `${item.type} \xB7 \u672A\u8BB0\u5F55\u65F6\u95F4`;
    const pbar = mode === "partial" && item.prog > 0 ? `<div class="pbar"><div class="pfill" style="width:${pct}%"></div></div>` : "";
    const air = airStatusBadge(item, mode);
    const stars = item.myRating ? `<div class="stars">${starsSVG(item.myRating)}</div>` : "";
    const via = item.viaPlayer ? `<div class="badge via">${playerLabel(item.viaPlayer)}</div>` : "";
    const artStyle = item.poster ? `background:${item.art};background-image:url('${item.poster}');background-size:cover;background-position:center;` : `background:${item.art};`;
    return `<div class="wh-card poster" data-fntv-glass-exclude="" data-idx="${idx}" data-guid="${item.guid}" data-name="${item.name}" data-sub="${sub}" data-prog="${item.prog}">
        <div class="art" style="${artStyle}"></div>
        <div class="scrim"></div>${air}${via}${pbar}
        <div class="meta">${stars}<div class="name">${item.name}</div><div class="sub">${sub}</div></div>
      </div>`;
  }
  function renderWall() {
    const doneRow = $("wh-row-done");
    const partialRow = $("wh-row-partial");
    if (!doneRow || !partialRow) return;
    const list = filteredData();
    const done = list.filter((i) => i.prog >= 1);
    const partial = list.filter((i) => i.prog < 1);
    const idxOf = /* @__PURE__ */ new Map();
    curData.forEach((it, i) => {
      if (!idxOf.has(it)) idxOf.set(it, i);
    });
    doneRow.innerHTML = done.length ? done.map((i) => {
      var _a;
      return cardHTML(i, (_a = idxOf.get(i)) != null ? _a : 0, "done");
    }).join("") : '<div class="wh-col-empty">\u6682\u65E0\u5DF2\u770B\u5B8C\u7684\u4F5C\u54C1</div>';
    partialRow.innerHTML = partial.length ? partial.map((i) => {
      var _a;
      return cardHTML(i, (_a = idxOf.get(i)) != null ? _a : 0, "partial");
    }).join("") : '<div class="wh-col-empty">\u6682\u65E0\u5728\u89C2\u770B\u7684\u4F5C\u54C1</div>';
    const dc = $("wh-done-count");
    if (dc) dc.textContent = String(done.length);
    const pc = $("wh-partial-count");
    if (pc) pc.textContent = String(partial.length);
    [doneRow, partialRow].forEach((row) => {
      row.querySelectorAll(".wh-card").forEach((c) => {
        const idx = parseInt(c.dataset.idx || "0", 10);
        c.addEventListener("click", () => openDetail(idx));
        const badge = c.querySelector(".badge.air.air-btn");
        if (badge) badge.addEventListener("click", (e) => {
          e.stopPropagation();
          openAirMenu(badge, curData[idx]);
        });
      });
    });
  }
  function showSkeleton(n = 8) {
    const doneRow = $("wh-row-done");
    const partialRow = $("wh-row-partial");
    let h = "";
    for (let i = 0; i < n; i++) h += '<div class="wh-skel"></div>';
    if (doneRow) doneRow.innerHTML = h;
    if (partialRow) partialRow.innerHTML = h;
  }
  function updatePillCounts() {
    const bar = topBtnsBar();
    if (!bar) return;
    const counts = { "\u5168\u90E8": curData.length, "\u7535\u5F71": 0, "\u5267\u96C6": 0, "\u52A8\u6F2B": 0 };
    for (const it of curData) {
      if (it.type === "\u7535\u5F71" || it.type === "\u5267\u96C6" || it.type === "\u52A8\u6F2B") counts[it.type]++;
    }
    bar.querySelectorAll(".wh-pill").forEach((p) => {
      const f = p.dataset.f || "";
      if (counts[f] !== void 0) p.textContent = `${f} (${counts[f]})`;
    });
  }
  var _heatTipBound = false;
  var _heatRange = "year";
  function renderChart() {
    const wrap = $("wh-chart-wrap");
    const tip = $("wh-chart-tip");
    const heat = $("wh-heat");
    if (!wrap || !tip || !heat) return;
    const dayMs = 864e5;
    const today = /* @__PURE__ */ new Date();
    today.setHours(0, 0, 0, 0);
    const freshCount = /* @__PURE__ */ new Map();
    for (const it of curData) {
      const ts = lastPlayedTs(it);
      if (!ts) continue;
      const d = new Date(ts);
      d.setHours(0, 0, 0, 0);
      const key = `${d.getFullYear()}-${d.getMonth()}-${d.getDate()}`;
      freshCount.set(key, (freshCount.get(key) || 0) + 1);
    }
    const dayCount = /* @__PURE__ */ new Map();
    const mergeKeys = /* @__PURE__ */ new Set([...freshCount.keys(), ..._dayCountCache.keys()]);
    for (const k of mergeKeys) dayCount.set(k, Math.max(freshCount.get(k) || 0, _dayCountCache.get(k) || 0));
    for (const [k, v] of dayCount) _dayCountCache.set(k, v);
    saveDayCount(dayCount);
    let activeDays = 0;
    for (let i = 0; i < 30; i++) {
      const d = new Date(today.getTime() - i * dayMs);
      const key = `${d.getFullYear()}-${d.getMonth()}-${d.getDate()}`;
      if ((dayCount.get(key) || 0) > 0) activeDays++;
    }
    let NUM_WEEKS;
    let start;
    let end = new Date(today.getTime());
    if (_heatRange === "week") {
      NUM_WEEKS = 1;
      start = new Date(today.getTime());
    } else if (_heatRange === "month") {
      NUM_WEEKS = 5;
      start = new Date(today.getTime() - (NUM_WEEKS - 1) * 7 * dayMs);
    } else if (_heatRange === "quarter") {
      NUM_WEEKS = 14;
      start = new Date(today.getTime() - (NUM_WEEKS - 1) * 7 * dayMs);
    } else if (_heatRange === "all") {
      let minYear = today.getFullYear();
      for (const k of dayCount.keys()) {
        const y = parseInt(k.split("-")[0], 10);
        if (!isNaN(y) && y >= 2e3 && y < minYear) minYear = y;
      }
      start = new Date(minYear, 0, 1);
      start.setDate(start.getDate() - start.getDay());
      const days = Math.round((today.getTime() - start.getTime()) / dayMs) + 1;
      NUM_WEEKS = Math.ceil(days / 7);
    } else {
      const y = today.getFullYear();
      start = new Date(y, 0, 1);
      start.setDate(start.getDate() - start.getDay());
      end = new Date(y, 11, 31);
      end.setDate(end.getDate() + (6 - end.getDay()));
      const days = Math.round((end.getTime() - start.getTime()) / dayMs) + 1;
      NUM_WEEKS = Math.ceil(days / 7);
    }
    start.setHours(0, 0, 0, 0);
    start.setDate(start.getDate() - start.getDay());
    const WEEKDAYS = ["\u65E5", "\u4E00", "\u4E8C", "\u4E09", "\u56DB", "\u4E94", "\u516D"];
    const CAL_CELL = 12, CAL_GAP = 4;
    const vertical = _heatRange === "year" || _heatRange === "all" || _heatRange === "quarter";
    let CELL = CAL_CELL, GAP = CAL_GAP;
    if (_heatRange === "week") {
      CELL = 36;
      GAP = 6;
    } else if (_heatRange === "month") {
      CELL = 27;
      GAP = 4;
    } else if (_heatRange === "quarter") {
      CELL = 18;
      GAP = 4;
    }
    const STEP = CELL + GAP;
    const weeks = [];
    const cursor = new Date(start);
    while (cursor <= end) {
      const col = [];
      for (let dow = 0; dow < 7; dow++) {
        const future = cursor > today;
        const key = `${cursor.getFullYear()}-${cursor.getMonth()}-${cursor.getDate()}`;
        const count = dayCount.get(key) || 0;
        col.push({ date: new Date(cursor), count: future ? 0 : count, future });
        cursor.setDate(cursor.getDate() + 1);
      }
      weeks.push(col);
    }
    const level = (c) => c <= 0 ? 0 : c === 1 ? 1 : c <= 3 ? 2 : c <= 5 ? 3 : 4;
    const monthLabels = [];
    let lastMonth = -1;
    let monthSkip = 0;
    weeks.forEach((wk, wi) => {
      const m = wk[0].date.getMonth();
      if (m !== lastMonth) {
        if (monthSkip % 2 === 0) {
          monthLabels.push({ left: wi * STEP, text: `${m + 1}\u6708` });
        }
        lastMonth = m;
        monthSkip++;
      }
    });
    const pad = (n) => n < 10 ? "0" + n : "" + n;
    const rangeLabel = _heatRange === "year" ? `${today.getFullYear()}\u5E74 1\u6708 \u2013 12\u6708` : `${start.getFullYear()}.${pad(start.getMonth() + 1)} \u2013 ${today.getFullYear()}.${pad(today.getMonth() + 1)}`;
    const RANGES = [
      { k: "week", t: "\u5468" },
      { k: "month", t: "\u6708" },
      { k: "quarter", t: "\u5B63" },
      { k: "year", t: "\u5E74" },
      { k: "all", t: "\u5168\u90E8" }
    ];
    const rangeBtns = RANGES.map(
      (r) => `<button type="button" class="wh-range-btn${_heatRange === r.k ? " active" : ""}" data-range="${r.k}">${r.t}</button>`
    ).join("");
    let bodyHTML;
    if (!vertical) {
      let hdays = '<div class="wh-heat-hdays">';
      for (let i = 0; i < 7; i++) hdays += `<span>${WEEKDAYS[i]}</span>`;
      hdays += "</div>";
      let cellsHTML = "";
      weeks.forEach((wk) => {
        for (const cell of wk) {
          const lv = cell.future ? -1 : level(cell.count);
          const cls = "wh-cell" + (cell.future ? " future" : lv > 0 ? " l" + lv : "");
          const ds = `${cell.date.getFullYear()}-${cell.date.getMonth() + 1}-${cell.date.getDate()}`;
          cellsHTML += `<div class="${cls}" data-date="${ds}" data-cnt="${cell.future ? 0 : cell.count}"></div>`;
        }
      });
      bodyHTML = `<div class="wh-heat-h">${hdays}<div class="wh-heat-hgrid">${cellsHTML}</div></div>`;
    } else {
      let cellsHTML = "";
      weeks.forEach((wk) => {
        let colHTML = '<div class="wh-heat-week">';
        for (const cell of wk) {
          const lv = cell.future ? -1 : level(cell.count);
          const cls = "wh-cell" + (cell.future ? " future" : lv > 0 ? " l" + lv : "");
          const ds = `${cell.date.getFullYear()}-${cell.date.getMonth() + 1}-${cell.date.getDate()}`;
          colHTML += `<div class="${cls}" data-date="${ds}" data-cnt="${cell.future ? 0 : cell.count}"></div>`;
        }
        cellsHTML += colHTML + "</div>";
      });
      const monthsHTML = monthLabels.map((m) => `<span class="wh-heat-month" style="left:${m.left}px">${m.text}</span>`).join("");
      let daysHTML = "";
      for (let i = 0; i < 7; i++) {
        const show = i === 1 || i === 3 || i === 5;
        daysHTML += `<span class="${show ? "show" : ""}">${WEEKDAYS[i]}</span>`;
      }
      bodyHTML = `
        <div class="wh-heat-days">${daysHTML}</div>
        <div class="wh-heat-scroll">
          <div class="wh-heat-inner">
            <div class="wh-heat-months">${monthsHTML}</div>
            <div class="wh-heat-cols">${cellsHTML}</div>
          </div>
        </div>`;
    }
    heat.innerHTML = `
      <div class="wh-heat-head">
        <div class="wh-heat-title-wrap">
          <div class="wh-heat-total">\u89C2\u5F71\u6D3B\u52A8\u70ED\u529B\u56FE</div>
          <div class="wh-heat-range-label" id="wh-heat-range-label">${rangeLabel}</div>
        </div>
        <div class="wh-heat-tools">
          <div class="wh-heat-range" id="wh-heat-range">${rangeBtns}</div>
          <div class="wh-heat-legend">\u5C11
            <span class="wh-cell l1" style="pointer-events:none"></span>
            <span class="wh-cell l2" style="pointer-events:none"></span>
            <span class="wh-cell l3" style="pointer-events:none"></span>
            <span class="wh-cell l4" style="pointer-events:none"></span>
            \u591A
          </div>
        </div>
      </div>
      <div class="wh-heat-body${vertical ? "" : " is-h"}">${bodyHTML}</div>`;
    heat.style.setProperty("--wh-cell", CELL + "px");
    heat.style.setProperty("--wh-gap", GAP + "px");
    if (!_heatTipBound) {
      _heatTipBound = true;
      heat.addEventListener("mouseover", (e) => {
        const t2 = e.target;
        if (!t2.classList || !t2.classList.contains("wh-cell") || t2.classList.contains("future")) return;
        const cnt = parseInt(t2.dataset.cnt || "0", 10);
        const ds = t2.dataset.date || "";
        tip.innerHTML = cnt > 0 ? `${ds} \xB7 <b>${cnt} \u90E8\u4F5C\u54C1</b>` : `${ds} \xB7 \u672A\u89C2\u770B`;
        const r = t2.getBoundingClientRect();
        const wr = wrap.getBoundingClientRect();
        tip.style.left = r.left - wr.left + r.width / 2 + "px";
        tip.style.top = r.top - wr.top - 6 + "px";
        tip.classList.add("show");
      });
      heat.addEventListener("mouseout", () => tip.classList.remove("show"));
      heat.addEventListener("click", (e) => {
        const b = e.target.closest(".wh-range-btn");
        if (!b) return;
        const r = b.dataset.range;
        if (r && r !== _heatRange) {
          _heatRange = r;
          renderChart();
        }
      });
    }
    const total = curData.length;
    const done = curData.filter((i) => i.prog >= 1).length;
    const doneRate = total ? Math.round(done / total * 100) : 0;
    const now = /* @__PURE__ */ new Date();
    const monthCount = curData.filter((it) => {
      const ts = lastPlayedTs(it);
      if (!ts) return false;
      const d = new Date(ts);
      return d.getFullYear() === now.getFullYear() && d.getMonth() === now.getMonth();
    }).length;
    const totalMs = curData.reduce((s, i) => s + (i.totalRuntimeMs || 0), 0);
    const totalH = Math.round(totalMs / 36e5);
    const elDays = $("wh-stat-days");
    if (elDays) elDays.textContent = String(activeDays);
    const elMonth = $("wh-stat-month");
    if (elMonth) elMonth.textContent = String(monthCount);
    const elTotal = $("wh-stat-total");
    if (elTotal) elTotal.textContent = String(totalH);
    const elRate = $("wh-stat-rate");
    if (elRate) elRate.textContent = String(doneRate);
  }
  function openDetail(idx) {
    curIdx = idx;
    const it = curData[idx];
    const set = (id, v) => {
      const e = $(id);
      if (e) e.textContent = v;
    };
    const setH = (id, v) => {
      const e = $(id);
      if (e) e.innerHTML = v;
    };
    const poster = $("wh-d-poster");
    if (poster) {
      if (it.poster) {
        poster.src = it.poster;
        poster.style.display = "block";
        poster.onerror = () => {
          poster.style.display = "none";
        };
      } else {
        poster.src = "";
        poster.style.display = "none";
      }
    }
    set("wh-d-name", it.name);
    set("wh-d-year", `${it.fn.year} \xB7 ${it.type}${it.totalRuntimeMs ? " \xB7 \u603B\u65F6\u957F " + fmtDur(it.totalRuntimeMs) : ""}`);
    setH("wh-d-chips", it.fn.genres.map((g) => `<span class="chip">${g}</span>`).join(""));
    setH("wh-d-ratings", renderRatings(it.fn.ratings));
    set("wh-d-overview", it.fn.overview);
    set("wh-d-cast", "\u4E3B\u6F14\uFF1A" + it.fn.cast.join(" / "));
    curRating = it.myRating;
    renderStars(curRating);
    const rv = $("wh-d-review");
    if (rv) rv.value = it.myReview || "";
    const sess = (it.sessions || []).map((s) => `<div class="wh-sess"><span>${s[0]}</span><span class="pos">${s[1]}</span></div>`).join("") || '<div class="wh-sess"><span>\u6682\u65E0\u5206\u6BB5\u8BB0\u5F55</span></div>';
    setH("wh-d-sessions", sess);
    const panelRoot = $(PANEL_ID2);
    if (panelRoot) {
      const detailCard = panelRoot.querySelector(".wh-detail");
      if (detailCard) {
        const isLight = panelRoot.classList.contains("light");
        detailCard.style.setProperty("background", isLight ? "#fff" : "#161618", "important");
        const body = detailCard.querySelector(".body");
        if (body) body.style.setProperty("background", isLight ? "#fff" : "#161618", "important");
      }
    }
    $("wh-detail").classList.add("show");
    const pr = $(PANEL_ID2);
    if (pr) pr.classList.add("wh-detail-open");
    hideTopBtns();
    enrichDetailOnDemand(idx);
  }
  function closeDetail() {
    const detail = $("wh-detail");
    if (detail) detail.classList.remove("show");
    const pr = $(PANEL_ID2);
    if (pr) pr.classList.remove("wh-detail-open");
    if (pr && pr.classList.contains("show")) showTopBtns();
  }
  function fnosRoutePrefix(type) {
    if (type === "\u7535\u5F71") return "movie";
    if (type === "\u5267\u96C6" || type === "\u52A8\u6F2B") return "tv";
    if (type === "\u5176\u4ED6") return "other";
    return "movie";
  }
  function viewItemInFnos(item) {
    if (!item.guid) return;
    const prefix = fnosRoutePrefix(item.type);
    const url = `${location.origin}/v/${prefix}/${item.guid}`;
    try {
      location.href = url;
    } catch {
    }
  }
  var ART_PALETTE = [
    "#3a2a1a,#120c08",
    "#3a1a2a,#140810",
    "#1a2a3a,#081018",
    "#2a1a3a,#100818",
    "#2a2a1a,#101008",
    "#10283a,#04101c",
    "#2a2410,#100c04",
    "#3a2010,#140a04",
    "#3a1010,#140404",
    "#1a2a2a,#080810",
    "#2a1a1a,#100808",
    "#102a2a,#04100c"
  ];
  function artForName(name) {
    let h = 0;
    for (let i = 0; i < name.length; i++) h = (h << 5) - h + name.charCodeAt(i) | 0;
    const idx = Math.abs(h) % ART_PALETTE.length;
    const [a, b] = ART_PALETTE[idx].split(",");
    return grad(a, b);
  }
  var _posterCache2 = /* @__PURE__ */ new Map();
  var _POSTER_LS_KEY = "fntv_wh_poster_cache_v1";
  var _posterCacheLoaded = false;
  function loadPosterCache() {
    if (_posterCacheLoaded) return;
    _posterCacheLoaded = true;
    try {
      const raw = localStorage.getItem(_POSTER_LS_KEY);
      if (!raw) return;
      const obj = JSON.parse(raw);
      for (const k in obj) _posterCache2.set(k, obj[k]);
    } catch {
    }
  }
  function savePosterCache() {
    try {
      const obj = {};
      _posterCache2.forEach((v, k) => {
        obj[k] = v;
      });
      localStorage.setItem(_POSTER_LS_KEY, JSON.stringify(obj));
    } catch {
    }
  }
  var _dayCountCache = /* @__PURE__ */ new Map();
  var _DAYCOUNT_LS_KEY = "fntv_wh_daycount_v1";
  var _dayCountLoaded = false;
  function loadPersistedDayCount() {
    if (_dayCountLoaded) return;
    try {
      const raw = localStorage.getItem(_DAYCOUNT_LS_KEY);
      if (!raw) {
        _dayCountLoaded = true;
        return;
      }
      const obj = JSON.parse(raw);
      for (const k in obj) {
        const y = parseInt(k.split("-")[0], 10);
        if (typeof obj[k] !== "number" || isNaN(y) || y < 2e3) delete obj[k];
      }
      for (const k in obj) _dayCountCache.set(k, obj[k]);
      _dayCountLoaded = true;
    } catch {
    }
  }
  function saveDayCount(map) {
    try {
      const prevRaw = localStorage.getItem(_DAYCOUNT_LS_KEY);
      const prev = prevRaw ? JSON.parse(prevRaw) : {};
      const obj = {};
      for (const k in prev) {
        const y = parseInt(k.split("-")[0], 10);
        if (typeof prev[k] === "number" && !isNaN(y) && y >= 2e3) obj[k] = prev[k];
      }
      map.forEach((v, k) => {
        obj[k] = Math.max(obj[k] || 0, v);
      });
      localStorage.setItem(_DAYCOUNT_LS_KEY, JSON.stringify(obj));
    } catch {
    }
  }
  function isGuidLike(s) {
    if (!s || s.length < 20) return false;
    if (/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(s)) return true;
    if (/^[0-9a-f]{20,}$/i.test(s)) return true;
    return false;
  }
  var _localWatchItems = /* @__PURE__ */ new Map();
  var _LOCAL_LS_KEY = "fntv_wh_local_v1";
  var _localWatchLoaded = false;
  function loadLocalWatch() {
    if (_localWatchLoaded) return;
    _localWatchLoaded = true;
    try {
      const raw = localStorage.getItem(_LOCAL_LS_KEY);
      if (!raw) return;
      const arr = JSON.parse(raw);
      if (Array.isArray(arr)) {
        for (const it of arr) if (it && it.key) _localWatchItems.set(it.key, it);
      }
    } catch {
    }
  }
  function saveLocalWatch() {
    try {
      const arr = [];
      _localWatchItems.forEach((v) => arr.push(v));
      localStorage.setItem(_LOCAL_LS_KEY, JSON.stringify(arr));
    } catch {
    }
  }
  function playerLabel(p) {
    if (p === "potplayer") return "PotPlayer";
    if (p === "mpv") return "MPV";
    if (p === "\u5185\u7F6E") return "\u5185\u7F6E\u64AD\u653E";
    if (p) return p;
    return "\u672C\u5730\u64AD\u653E";
  }
  var _ratingCache = /* @__PURE__ */ new Map();
  var _RATING_LS_KEY = "fntv_wh_ratings_v1";
  var _ratingCacheLoaded = false;
  function loadPersistedRatings() {
    if (_ratingCacheLoaded) return;
    _ratingCacheLoaded = true;
    try {
      const raw = localStorage.getItem(_RATING_LS_KEY);
      if (!raw) return;
      const obj = JSON.parse(raw);
      for (const k in obj) if (obj[k] && typeof obj[k].r === "number") _ratingCache.set(k, obj[k]);
    } catch {
    }
  }
  function saveRatings() {
    try {
      const obj = {};
      _ratingCache.forEach((v, k) => {
        obj[k] = v;
      });
      localStorage.setItem(_RATING_LS_KEY, JSON.stringify(obj));
    } catch {
    }
  }
  var _airOverride = /* @__PURE__ */ new Map();
  var _AIR_OVERRIDE_LS_KEY = "fntv_wh_air_override_v1";
  var _airOverrideLoaded = false;
  function loadAirOverride() {
    if (_airOverrideLoaded) return;
    _airOverrideLoaded = true;
    try {
      const raw = localStorage.getItem(_AIR_OVERRIDE_LS_KEY);
      if (!raw) return;
      const obj = JSON.parse(raw);
      for (const k in obj) if (obj[k] === "ended" || obj[k] === "ongoing") _airOverride.set(k, obj[k]);
    } catch {
    }
  }
  function saveAirOverride() {
    try {
      const obj = {};
      _airOverride.forEach((v, k) => {
        obj[k] = v;
      });
      localStorage.setItem(_AIR_OVERRIDE_LS_KEY, JSON.stringify(obj));
    } catch {
    }
  }
  function airOverrideKey(it) {
    return it.guid || it.name || "";
  }
  function applyAirOverride(it) {
    const k = airOverrideKey(it);
    if (k && _airOverride.has(k)) it.airStatusOverride = _airOverride.get(k);
  }
  var _CURDATA_LS_KEY = "fntv_wh_curdata_v1";
  function saveCurData() {
    try {
      const slim = curData.filter((i) => i.guid).map((i) => ({
        guid: i.guid,
        name: i.name,
        type: i.type,
        last: i.last,
        lastPlayedAt: i.lastPlayedAt,
        totalRuntimeMs: i.totalRuntimeMs,
        prog: i.prog,
        started: i.started,
        myRating: i.myRating,
        myReview: i.myReview,
        airStatus: i.airStatus,
        fn: { year: i.fn.year, genres: i.fn.genres, cast: i.fn.cast, ratings: i.fn.ratings, overview: i.fn.overview }
      }));
      localStorage.setItem(_CURDATA_LS_KEY, JSON.stringify(slim));
    } catch (e) {
      logger_default.warn(LOG, "saveCurData \u5931\u8D25:", (e == null ? void 0 : e.message) || e);
    }
  }
  function restoreCurData() {
    try {
      const raw = localStorage.getItem(_CURDATA_LS_KEY);
      if (!raw) return false;
      const arr = JSON.parse(raw);
      if (!Array.isArray(arr) || !arr.length) return false;
      curData = arr.map((it, i) => {
        const pc = it.guid ? _posterCache2.get(it.guid) : void 0;
        return {
          guid: it.guid || "",
          name: it.name || "\u672A\u77E5\u4F5C\u54C1",
          type: it.type || "\u5176\u4ED6",
          last: it.last || "\u672A\u8BB0\u5F55\u65F6\u95F4",
          lastPlayedAt: it.lastPlayedAt || 0,
          totalRuntimeMs: it.totalRuntimeMs || 0,
          prog: typeof it.prog === "number" ? it.prog : 0,
          started: !!it.started,
          art: artForName(it.name || `item-${i}`),
          poster: pc && pc.poster || "",
          fn: it.fn || { year: (/* @__PURE__ */ new Date()).getFullYear(), genres: ["\u672A\u5206\u7C7B"], cast: [], ratings: { tmdb: 0, tmdbVotes: 0, douban: 0, doubanVotes: 0 }, overview: "\u6682\u65E0\u7B80\u4ECB\uFF08\u6765\u81EA\u98DE\u725B\u5F71\u89C6\uFF09" },
          myRating: it.myRating || 0,
          myReview: it.myReview || "",
          sessions: it.lastPlayedAt ? [[formatDate(it.lastPlayedAt), ""]] : [],
          airStatus: it.airStatus
        };
      });
      curData.forEach(applyAirOverride);
      return true;
    } catch (e) {
      logger_default.warn(LOG, "restoreCurData \u5931\u8D25:", (e == null ? void 0 : e.message) || e);
      return false;
    }
  }
  ipcRenderer.on("fntv:watch-recorded", (_e, d) => {
    try {
      const ts = d && typeof d.ts === "number" ? d.ts : Date.now();
      const dd = new Date(ts);
      dd.setHours(0, 0, 0, 0);
      const key = `${dd.getFullYear()}-${dd.getMonth()}-${dd.getDate()}`;
      _dayCountCache.set(key, (_dayCountCache.get(key) || 0) + 1);
      const lk = d && d.guid ? d.guid : d && d.title || "";
      if (lk && !(isGuidLike(lk) && !(d && d.guid))) {
        const prev = _localWatchItems.get(lk);
        _localWatchItems.set(lk, {
          key: lk,
          guid: d && d.guid || prev && prev.guid || void 0,
          name: d && d.title || prev && prev.name || d && d.guid || "\u672A\u77E5\u4F5C\u54C1",
          type: d && d.type ? mapType(d.type) : prev && prev.type || "\u5176\u4ED6",
          player: d && d.player || prev && prev.player || "",
          lastPlayedAt: ts
        });
        saveLocalWatch();
      }
      if (d && d.guid) {
        const it = curData.find((i) => i.guid === d.guid);
        if (it) it.lastPlayedAt = ts;
      }
      saveDayCount(_dayCountCache);
      if ($("wh-chart-wrap")) renderChart();
    } catch (e) {
      logger_default.warn("[watchHistory] \u8BB0\u5F55\u672C\u5730\u89C2\u770B\u5931\u8D25:", (e == null ? void 0 : e.message) || e);
    }
  });
  function enrichDetailOnDemand(idx) {
    const it = curData[idx];
    if (!it || !it.guid) return;
    ipcRenderer.invoke("douban:enrich-one", {
      guid: it.guid,
      douban_id: it.douban_id || 0,
      title: it.name,
      type: it.type,
      release_date: "",
      air_date: "",
      vote_average: it.fn.ratings.tmdb
    }).then((e) => {
      if (!e) return;
      const m = curData[idx];
      if (!m) return;
      if (Array.isArray(e.genres) && e.genres.length) m.fn.genres = e.genres;
      if (typeof e.category === "string" && e.category) m.type = e.category;
      if (typeof e.air_status === "string") m.airStatus = e.air_status;
      if (typeof e.tmdb_rating === "number" && e.tmdb_rating > 0) m.fn.ratings.tmdb = e.tmdb_rating;
      else if (typeof e.fnos_rating === "number" && e.fnos_rating > 0) m.fn.ratings.tmdb = e.fnos_rating;
      if (typeof e.tmdb_votes === "number") m.fn.ratings.tmdbVotes = e.tmdb_votes;
      if (typeof e.douban_rating === "number") m.fn.ratings.douban = e.douban_rating;
      if (typeof e.douban_votes === "number") m.fn.ratings.doubanVotes = e.douban_votes;
      applyAirOverride(m);
      saveCurData();
      if (curIdx === idx && $("wh-detail") && $("wh-detail").classList.contains("show")) {
        const setH = (id, v) => {
          const el = $(id);
          if (el) el.innerHTML = v;
        };
        setH("wh-d-chips", m.fn.genres.map((g) => `<span class="chip">${g}</span>`).join(""));
        setH("wh-d-ratings", renderRatings(m.fn.ratings));
      }
    }).catch(() => {
    });
  }
  var _recordedVideos = /* @__PURE__ */ new WeakSet();
  document.addEventListener("play", (ev) => {
    const v = ev.target;
    if (!v || v.tagName !== "VIDEO" || _recordedVideos.has(v)) return;
    _recordedVideos.add(v);
    try {
      const ts = Date.now();
      const dd = new Date(ts);
      dd.setHours(0, 0, 0, 0);
      const key = `${dd.getFullYear()}-${dd.getMonth()}-${dd.getDate()}`;
      _dayCountCache.set(key, (_dayCountCache.get(key) || 0) + 1);
      saveDayCount(_dayCountCache);
      if ($("wh-chart-wrap")) renderChart();
    } catch (e) {
      logger_default.warn("[watchHistory] \u8BB0\u5F55\u539F\u751F\u64AD\u653E\u5931\u8D25:", (e == null ? void 0 : e.message) || e);
    }
  }, true);
  function pickImg(v, preferLargest = false) {
    let s = "";
    const extract = (it) => {
      if (typeof it === "string") return it;
      if (!it || typeof it !== "object") return "";
      return it.file_path || it.url || it.path || it.image || it.src || "";
    };
    if (typeof v === "string") s = v;
    else if (Array.isArray(v) && v.length) {
      let best = v[0];
      if (preferLargest) {
        let bestSize = 0;
        for (const it of v) {
          const w = it && (it.width || it.w) || 0;
          const h = it && (it.height || it.h) || 0;
          const sz = w * h;
          if (sz > bestSize) {
            bestSize = sz;
            best = it;
          }
        }
      }
      s = extract(best);
    }
    if (!s) return "";
    if (s.startsWith("http") || s.includes("sys/img")) return s;
    return "sys/img" + (s.startsWith("/") ? s : "/" + s);
  }
  async function fetchItemPoster(guid) {
    try {
      const base = location.origin;
      const path = `/v/api/v1/item/${guid}`;
      const authx = await ipcRenderer.invoke("fnos-gen-authx", path);
      const ctrl = new AbortController();
      const timer2 = setTimeout(() => ctrl.abort(), 4e3);
      let resp;
      try {
        resp = await fetch(`${base}${path}`, { credentials: "include", headers: { "Authx": authx }, signal: ctrl.signal });
      } finally {
        clearTimeout(timer2);
      }
      if (!resp.ok) return { poster: "", overview: "" };
      const json = await resp.json();
      const d = json && json.data || {};
      const rel = pickImg(d.posters, true);
      const poster = rel ? rel.startsWith("http") ? rel : base + "/v/api/v1/" + rel : "";
      const overview = d.overview || d.tv_overview || d.parent_overview || "";
      return { poster, overview };
    } catch {
      return { poster: "", overview: "" };
    }
  }
  function fmtDur(ms) {
    if (!ms || ms < 6e4) return "";
    const totalMin = Math.round(ms / 6e4);
    const h = Math.floor(totalMin / 60);
    const m = totalMin % 60;
    if (h > 0) return m > 0 ? `${h}\u5C0F\u65F6${m}\u5206` : `${h}\u5C0F\u65F6`;
    return `${m}\u5206`;
  }
  function mapType(t2) {
    if (!t2) return "\u5176\u4ED6";
    const s = String(t2).toLowerCase();
    if (s.includes("movie") || s === "1") return "\u7535\u5F71";
    if (s.includes("series") || s === "2") return "\u5267\u96C6";
    if (s.includes("anime") || s.includes("cartoon")) return "\u52A8\u6F2B";
    return "\u5176\u4ED6";
  }
  async function loadWatchData(force = false) {
    try {
      const resp = await ipcRenderer.invoke("douban:get-watched-items", force).catch(() => null);
      const items = resp && Array.isArray(resp.items) ? resp.items : Array.isArray(resp) ? resp : null;
      const libraryTotal = resp && typeof resp.libraryTotal === "number" ? resp.libraryTotal : 0;
      if (!items || items.length === 0) {
        logger_default.info(LOG, "\u98DE\u725B\u8FD4\u56DE\u7A7A/\u5931\u8D25\uFF0C\u4FDD\u7559\u793A\u4F8B\u6570\u636E");
        return { count: 0, from: "sample", libraryTotal: 0 };
      }
      const mapped = items.map((it, i) => {
        let lpMs = 0;
        const lp = it.last_played;
        if (lp) {
          if (typeof lp === "number") lpMs = lp < 1e12 ? lp * 1e3 : lp;
          else {
            const p = Date.parse(lp);
            if (!Number.isNaN(p)) lpMs = p;
          }
          if (lpMs < MIN_VALID_TS) lpMs = 0;
        }
        return {
          guid: it.guid || "",
          name: it.title || "\u672A\u77E5\u4F5C\u54C1",
          // 分类标签：主进程已按 fnOS 类型给出 电影/剧集（TV 基分类），TMDB 命中时可升级为 动漫；
          // 缺字段时回退到 mapType（仍可能落到"其他"，仅极罕见未知类型）。
          type: typeof it.category === "string" && it.category ? it.category : mapType(it.type),
          last: lpMs ? formatAgo(lpMs) : "\u672A\u8BB0\u5F55\u65F6\u95F4",
          lastPlayedAt: lpMs,
          totalRuntimeMs: typeof it.total_runtime_ms === "number" && it.total_runtime_ms > 0 ? it.total_runtime_ms : 0,
          prog: typeof it.progress === "number" ? Math.min(1, Math.max(0, it.progress)) : it.watched ? 1 : 0,
          started: it.started ? true : false,
          art: artForName(it.title || `item-${i}`),
          poster: "",
          fn: {
            year: it.year || (/* @__PURE__ */ new Date()).getFullYear(),
            // TMDB 中文类型标签；主进程已尽力获取，空则回退"未分类"（满足"获取不到显示未分类"）。
            genres: Array.isArray(it.genres) && it.genres.length ? it.genres : typeof it.genre === "string" ? [it.genre] : ["\u672A\u5206\u7C7B"],
            cast: Array.isArray(it.cast) ? it.cast : [],
            ratings: {
              tmdb: typeof it.fnos_rating === "number" ? it.fnos_rating : 0,
              tmdbVotes: typeof it.tmdb_votes === "number" ? it.tmdb_votes : 0,
              douban: typeof it.douban_rating === "number" ? it.douban_rating : 0,
              doubanVotes: typeof it.douban_votes === "number" ? it.douban_votes : 0
            },
            overview: it.overview || "\u6682\u65E0\u7B80\u4ECB\uFF08\u6765\u81EA\u98DE\u725B\u5F71\u89C6\uFF09"
          },
          myRating: 0,
          myReview: "",
          sessions: lpMs ? [[formatDate(lpMs), ""]] : [],
          airStatus: typeof it.air_status === "string" ? it.air_status : void 0,
          douban_id: it.douban_id || 0
        };
      });
      loadPosterCache();
      const CHUNK = 4;
      for (let i = 0; i < mapped.length; i += CHUNK) {
        const slice = mapped.slice(i, i + CHUNK);
        await Promise.all(slice.map(async (m) => {
          if (!m.guid) return;
          const cached = _posterCache2.get(m.guid);
          if (cached) {
            m.poster = cached.poster;
            if (cached.overview && !m.fn.overview) m.fn.overview = cached.overview;
          } else {
            const res = await fetchItemPoster(m.guid);
            m.poster = res.poster;
            if (res.overview) m.fn.overview = res.overview;
            if (res.poster || res.overview) _posterCache2.set(m.guid, res);
          }
        }));
      }
      savePosterCache();
      for (const m of mapped) {
        const saved = m.guid && _ratingCache.get(m.guid) || _ratingCache.get(m.name);
        if (saved && saved.r > 0) {
          m.myRating = saved.r;
          m.myReview = saved.rv;
        }
      }
      loadLocalWatch();
      const fnosKeys = new Set(mapped.map((m) => m.guid).filter(Boolean));
      for (const lw of _localWatchItems.values()) {
        if (lw.guid && fnosKeys.has(lw.guid)) continue;
        const lt = lw.type || "";
        if (lt !== "\u5267\u96C6" && lt !== "\u7535\u5F71" && lt !== "\u52A8\u6F2B") continue;
        if (!lw.guid && isGuidLike(lw.name)) continue;
        const lpMs = lw.lastPlayedAt;
        mapped.push({
          guid: lw.guid || "",
          name: lw.name || "\u672A\u77E5\u4F5C\u54C1",
          type: lw.type || "\u5176\u4ED6",
          last: lpMs ? formatAgo(lpMs) : "\u672A\u8BB0\u5F55\u65F6\u95F4",
          lastPlayedAt: lpMs,
          prog: 0,
          // 本地仅记「播放过」，精确进度以飞牛回传为准
          started: true,
          // 有播放痕迹 → 归「在观看」列（飞牛已标看完则走 fnOS 条目）
          art: grad("#241a30", "#0c0814"),
          poster: "",
          fn: { year: (/* @__PURE__ */ new Date()).getFullYear(), genres: ["\u672A\u5206\u7C7B"], cast: [], ratings: { tmdb: 0, tmdbVotes: 0, douban: 0, doubanVotes: 0 }, overview: `\u901A\u8FC7 ${playerLabel(lw.player)} \u672C\u5730\u64AD\u653E` },
          myRating: 0,
          myReview: "",
          sessions: lpMs ? [[formatDate(lpMs), ""]] : [],
          viaPlayer: lw.player
        });
      }
      for (const m of mapped) applyAirOverride(m);
      curData = mapped;
      logger_default.info(LOG, `\u5DF2\u52A0\u8F7D ${mapped.length} \u6761\u89C2\u770B\u8BB0\u5F55\uFF08\u98DE\u725B ${fnosKeys.size} + \u672C\u5730\u5408\u5E76 ${mapped.length - fnosKeys.size}\uFF09`);
      return { count: mapped.length, from: "real", libraryTotal };
    } catch (e) {
      logger_default.warn(LOG, "loadWatchData \u5931\u8D25:", e && e.message);
      return { count: 0, from: "sample", libraryTotal: 0 };
    }
  }
  function formatAgo(ts) {
    try {
      const d = new Date(ts);
      const diff = Date.now() - d.getTime();
      const mins = Math.floor(diff / 6e4);
      if (mins < 60) return `${mins} \u5206\u949F\u524D`;
      const hrs = Math.floor(mins / 60);
      if (hrs < 24) return `${hrs} \u5C0F\u65F6\u524D`;
      const days = Math.floor(hrs / 24);
      if (days < 30) return `${days} \u5929\u524D`;
      const months = Math.floor(days / 30);
      return `${months} \u4E2A\u6708\u524D`;
    } catch {
      return "";
    }
  }
  function formatDate(ts) {
    try {
      const d = new Date(ts);
      const mm = String(d.getMonth() + 1).padStart(2, "0");
      const dd = String(d.getDate()).padStart(2, "0");
      const hh = String(d.getHours()).padStart(2, "0");
      const mi = String(d.getMinutes()).padStart(2, "0");
      return `${mm}-${dd} ${hh}:${mi}`;
    } catch {
      return "";
    }
  }
  var MIN_VALID_TS = 9466848e5;
  function parseSessionDate(s) {
    if (!s) return 0;
    const m = s.match(/^(\d{1,2})-(\d{1,2})[ T](\d{1,2}):(\d{1,2})/);
    if (m) {
      const mo = parseInt(m[1], 10), da = parseInt(m[2], 10);
      if (mo >= 1 && mo <= 12 && da >= 1 && da <= 31) {
        const d = /* @__PURE__ */ new Date();
        d.setMonth(mo - 1, da);
        d.setHours(parseInt(m[3], 10), parseInt(m[4], 10), 0, 0);
        return d.getTime();
      }
      return 0;
    }
    const direct = Date.parse(s);
    if (!Number.isNaN(direct)) {
      const d = new Date(direct);
      if (d.getFullYear() > 2e3) return direct;
    }
    return 0;
  }
  function lastPlayedTs(it) {
    if (it.lastPlayedAt) return it.lastPlayedAt;
    let best = 0;
    for (const s of it.sessions || []) {
      const t2 = parseSessionDate(s[0]);
      if (t2 > best) best = t2;
    }
    return best;
  }
  async function syncFnos() {
    const sb = $("wh-sync");
    if (sb && sb.classList.contains("busy")) return;
    if (sb) sb.classList.add("busy");
    try {
      toast("\u6B63\u5728\u4ECE\u98DE\u725B\u5F71\u89C6\u540C\u6B65\u6700\u65B0\u89C2\u770B\u6570\u636E\u2026");
      showSkeleton();
      const result = await loadWatchData(true);
      if (result.from === "real") {
        saveCurData();
        renderWall();
        renderChart();
        updatePillCounts();
        const sub = $("wh-sub");
        const total = result.libraryTotal || curData.length;
        const done = curData.filter((i) => i.prog >= 1).length;
        const partial = curData.length - done;
        const activeDaysEl = $("wh-stat-days");
        const activeDays = activeDaysEl ? parseInt(activeDaysEl.textContent || "0", 10) : 0;
        const monthCountEl = $("wh-stat-month");
        const monthCount = monthCountEl ? parseInt(monthCountEl.textContent || "0", 10) : 0;
        if (sub) sub.innerHTML = buildSubtitleHTML(total, done, partial, activeDays, monthCount, false);
        toast(`\u5DF2\u540C\u6B65 ${result.count} \u90E8\u89C2\u770B\u8BB0\u5F55\uFF08\u542B\u90E8\u5206\u770B\uFF09`);
      } else {
        toast("\u540C\u6B65\u5931\u8D25\uFF1A\u672A\u80FD\u83B7\u53D6\u98DE\u725B\u6570\u636E\uFF08\u53EF\u80FD\u672A\u767B\u5F55\u6216\u7F51\u7EDC\u95EE\u9898\uFF09");
      }
    } finally {
      if (sb) sb.classList.remove("busy");
    }
  }
  function toast(msg) {
    const t2 = $("wh-toast");
    if (!t2) return;
    t2.textContent = msg;
    t2.classList.add("show");
    setTimeout(() => t2.classList.remove("show"), 1800);
  }
  function paintBg(root) {
    const light = root.classList.contains("light");
    const tint = light ? "rgba(246,246,251,.82)" : "rgba(15,15,20,.88)";
    const sheen1 = light ? ".10" : ".05";
    const sheen2 = light ? ".028" : ".012";
    root.style.setProperty(
      "background",
      `linear-gradient(165deg,rgba(255,255,255,${sheen1}) 0%,rgba(255,255,255,${sheen2}) 100%),${tint}`,
      "important"
    );
    root.style.setProperty("background-color", tint, "important");
    root.style.setProperty("backdrop-filter", "none", "important");
    root.style.setProperty("-webkit-backdrop-filter", "none", "important");
  }
  function openPanel() {
    try {
      const __t0 = performance.now();
      if (!$(PANEL_ID2)) panelBuilt = false;
      buildPanel2();
      const root = $(PANEL_ID2);
      const light = detectLight();
      root.classList.toggle("light", light);
      paintBg(root);
      root.classList.add("show");
      showTopBtns();
      const tb = topBtnsBar();
      if (tb) tb.classList.toggle("light", light);
      paintBg(root);
      [300, 1e3, 2500].forEach((d) => window.setTimeout(() => {
        const cur = $(PANEL_ID2);
        if (cur && cur.classList.contains("show")) paintBg(cur);
      }, d));
      loadPersistedDayCount();
      loadPersistedRatings();
      loadAirOverride();
      renderChart();
      loadPosterCache();
      const hadCache = restoreCurData();
      if (hadCache) {
        renderWall();
        renderChart();
        updatePillCounts();
        try {
          logger_default.info(LOG, `[perf] \u7F13\u5B58\u9996\u5C4F(curData=${curData.length}) \u8017\u65F6 ${(performance.now() - __t0).toFixed(0)}ms`);
        } catch {
        }
        const done = curData.filter((i) => i.prog >= 1).length;
        const partial = curData.length - done;
        const sub = $("wh-sub");
        if (sub) sub.innerHTML = buildSubtitleHTML(curData.length, done, partial, 0, 0, false);
      } else {
        showSkeleton();
      }
      loadWatchData(false).then((result) => {
        try {
          logger_default.info(LOG, `[perf] \u6570\u636E\u52A0\u8F7D ${result.from} ${curData.length} \u6761\uFF0C\u8017\u65F6 ${(performance.now() - __t0).toFixed(0)}ms`);
        } catch {
        }
        saveCurData();
        renderWall();
        renderChart();
        requestAnimationFrame(() => paintBg(root));
        updatePillCounts();
        const sub = $("wh-sub");
        const done = curData.filter((i) => i.prog >= 1).length;
        const partial = curData.length - done;
        const total = result.from === "real" ? result.libraryTotal || curData.length : curData.length;
        const activeDaysEl = $("wh-stat-days");
        const activeDays = activeDaysEl ? parseInt(activeDaysEl.textContent || "0", 10) : 0;
        const monthCountEl = $("wh-stat-month");
        const monthCount = monthCountEl ? parseInt(monthCountEl.textContent || "0", 10) : 0;
        if (sub) sub.innerHTML = buildSubtitleHTML(total, done, partial, activeDays, monthCount, result.from !== "real");
        const sampleHint = root.querySelector(".wh-sample");
        if (sampleHint) {
          sampleHint.textContent = result.from === "real" ? "* \u6570\u636E\u6765\u81EA\u98DE\u725B\u5F71\u89C6 \xB7 \u70B9\u51FB\u300C\u7ACB\u5373\u540C\u6B65\u300D\u53EF\u5237\u65B0" : "* \u5F53\u524D\u4E3A\u793A\u4F8B\u6570\u636E\uFF1B\u70B9\u51FB\u300C\u7ACB\u5373\u540C\u6B65\u300D\u53EF\u62C9\u53D6\u771F\u5B9E\u8BB0\u5F55";
          if (result.from === "real") sampleHint.style.opacity = "0.6";
        }
      });
    } catch (err) {
      logger_default.error(LOG, "openPanel failed", err);
    }
  }
  function closePanel(goHome = false) {
    const root = $(PANEL_ID2);
    if (!root) return;
    root.classList.remove("show");
    hideTopBtns();
    const detail = root.querySelector("#wh-detail");
    if (detail) detail.classList.remove("show");
    root.classList.remove("wh-detail-open");
    root.querySelectorAll(".wh-card.focused").forEach((c) => c.classList.remove("focused"));
    if (goHome && isFntvTvPage()) {
      const p = (location.pathname || "").replace(/\/+$/, "");
      if (p !== "/v") {
        try {
          location.href = location.origin + "/v";
        } catch {
        }
      }
    }
  }
  function handle3() {
    try {
      bindWindowTopBtns();
      if (!injectEntry()) {
        const obs = new MutationObserver(() => {
          if (injectEntry()) obs.disconnect();
        });
        obs.observe(document.body || document.documentElement, { childList: true, subtree: true });
      }
      startKeepAlive();
      logger_default.info(LOG, "\u63D2\u4EF6\u5DF2\u52A0\u8F7D");
    } catch (err) {
      logger_default.error(LOG, "handle failed", err);
    }
  }
  registerHook("onReady" /* OnReady */, handle3);

  // src/web-entry.ts
  installDiag();
  function boot() {
    try {
      runHooks("onReady" /* OnReady */);
      console.log("[fntv-web] embyWall hooks fired (OnReady)");
    } catch (e) {
      console.error("[fntv-web] boot failed", e);
    }
  }
  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", boot);
  } else {
    boot();
  }
  if (typeof window !== "undefined") {
    window.__FNTV_BOOT__ = boot;
  }
})();
