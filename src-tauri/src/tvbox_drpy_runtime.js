/* AniBox TVBox drpy2 / CatVod Open JS 沙箱运行时
 * 运行于本地同源隐藏 WebView2（或 Node 单测环境），通过同步 XHR 调用 Rust 本地 HTTP 桥。
 * 保持零第三方外部依赖，支持 drpy2 常见规则语法（CSS && / json: / js: / 二级:* / lazy）
 * 以及独立 CatVod Open JS 模块（__JS_SPIDER__ / export default）。
 */
(function (root) {
  "use strict";

  const PC_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";
  const MOBILE_UA =
    "Mozilla/5.0 (Linux; Android 11; Pixel 5) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36";
  const UC_UA =
    "Mozilla/5.0 (Linux; U; Android 9; zh-CN; MI 9 Build/PKQ1.181121.001) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/57.0.2987.108 UCBrowser/12.5.5.1035 Mobile Safari/537.36";
  const IOS_UA =
    "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1";

  const UA_ALIASES = {
    PC_UA,
    MOBILE_UA,
    UC_UA,
    IOS_UA,
  };

  function resolveUaValue(val) {
    if (typeof val !== "string") return val;
    const t = val.trim();
    return UA_ALIASES[t] || val;
  }

  function resolveHeaders(hdrs) {
    const out = {};
    if (!hdrs || typeof hdrs !== "object") return out;
    for (const k of Object.keys(hdrs)) {
      out[k] = resolveUaValue(hdrs[k]);
    }
    return out;
  }

  // ───────────────────────── 基础编码与哈希（UTF-8 Base64 + MD5） ─────────────────────────

  function base64Encode(str) {
    const s = String(str ?? "");
    if (typeof Buffer !== "undefined") {
      return Buffer.from(s, "utf8").toString("base64");
    }
    const bytes = new TextEncoder().encode(s);
    let bin = "";
    for (let i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
    return btoa(bin);
  }

  function base64Decode(str) {
    const s = String(str ?? "").replace(/\s+/g, "");
    if (!s) return "";
    if (typeof Buffer !== "undefined") {
      return Buffer.from(s, "base64").toString("utf8");
    }
    const bin = atob(s);
    const bytes = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
    return new TextDecoder("utf-8", { fatal: false }).decode(bytes);
  }

  // 纯 JS RFC 1321 MD5（UTF-8 安全，供虎牙等签名规则使用）
  function md5(input) {
    const s = String(input ?? "");
    let bytes;
    if (typeof TextEncoder !== "undefined") {
      bytes = new TextEncoder().encode(s);
    } else if (typeof Buffer !== "undefined") {
      bytes = Buffer.from(s, "utf8");
    } else {
      bytes = [];
      for (let i = 0; i < s.length; i++) bytes.push(s.charCodeAt(i) & 0xff);
    }

    const origLen = bytes.length;
    const padLen = ((56 - ((origLen + 1) % 64)) + 64) % 64;
    const total = origLen + 1 + padLen + 8;
    const buf = new Uint8Array(total);
    buf.set(bytes, 0);
    buf[origLen] = 0x80;
    const bitLenLo = (origLen * 8) >>> 0;
    const bitLenHi = Math.floor((origLen * 8) / 0x100000000) >>> 0;
    const dv = new DataView(buf.buffer);
    dv.setUint32(total - 8, bitLenLo, true);
    dv.setUint32(total - 4, bitLenHi, true);

    const S = [
      7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22,
      5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
      4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23,
      6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21,
    ];
    const K = new Uint32Array(64);
    for (let i = 0; i < 64; i++) {
      K[i] = Math.floor(Math.abs(Math.sin(i + 1)) * 0x100000000) >>> 0;
    }

    let a0 = 0x67452301;
    let b0 = 0xefcdab89;
    let c0 = 0x98badcfe;
    let d0 = 0x10325476;

    for (let off = 0; off < total; off += 64) {
      const M = new Uint32Array(16);
      for (let j = 0; j < 16; j++) M[j] = dv.getUint32(off + j * 4, true);
      let A = a0,
        B = b0,
        C = c0,
        D = d0;
      for (let i = 0; i < 64; i++) {
        let F, g;
        if (i < 16) {
          F = (B & C) | (~B & D);
          g = i;
        } else if (i < 32) {
          F = (D & B) | (~D & C);
          g = (5 * i + 1) % 16;
        } else if (i < 48) {
          F = B ^ C ^ D;
          g = (3 * i + 5) % 16;
        } else {
          F = C ^ (B | ~D);
          g = (7 * i) % 16;
        }
        F = (F + A + K[i] + M[g]) >>> 0;
        A = D;
        D = C;
        C = B;
        B = (B + ((F << S[i]) | (F >>> (32 - S[i])))) >>> 0;
      }
      a0 = (a0 + A) >>> 0;
      b0 = (b0 + B) >>> 0;
      c0 = (c0 + C) >>> 0;
      d0 = (d0 + D) >>> 0;
    }

    function toHexLE(n) {
      let h = "";
      for (let i = 0; i < 4; i++) {
        h += ((n >>> (i * 8)) & 0xff).toString(16).padStart(2, "0");
      }
      return h;
    }
    return toHexLE(a0) + toHexLE(b0) + toHexLE(c0) + toHexLE(d0);
  }

  function urljoin(base, rel) {
    const r = String(rel ?? "").trim();
    if (!r) return "";
    if (/^https?:\/\//i.test(r)) return r;
    if (r.startsWith("//")) {
      const proto = /^https:/i.test(String(base || "")) ? "https:" : "http:";
      return proto + r;
    }
    try {
      return new URL(r, String(base || "http://localhost/")).href;
    } catch (_) {
      const b = String(base || "").replace(/\/+$/, "");
      return r.startsWith("/") ? b + r : b + "/" + r;
    }
  }

  function stringifyObj(obj) {
    if (!obj || typeof obj !== "object") return String(obj ?? "");
    return Object.keys(obj)
      .map((k) => encodeURIComponent(k) + "=" + encodeURIComponent(obj[k] ?? ""))
      .join("&");
  }

  function isDirectMediaUrl(u) {
    if (typeof u !== "string") return false;
    const p = u.split("?")[0].split("#")[0].toLowerCase();
    return /\.(m3u8|mp4|flv|mkv|ts)$/.test(p);
  }

  // ───────────────────────── 同步 HTTP 桥（走 Rust 本地代理） ─────────────────────────

  function syncHttp(url, opts) {
    opts = opts || {};
    const payload = {
      url: String(url || ""),
      method: String(opts.method || "GET").toUpperCase(),
      headers: resolveHeaders(opts.headers || {}),
      body: typeof opts.body === "string" ? opts.body : "",
      data: opts.data !== undefined ? opts.data : null,
      redirect: opts.redirect !== undefined ? Number(opts.redirect) : 1,
      buffer: opts.buffer !== undefined ? Number(opts.buffer) : 0,
      timeout: opts.timeout !== undefined ? Number(opts.timeout) : 15000,
    };

    if (typeof root.__DRPY_SYNC_REQ__ === "function") {
      return root.__DRPY_SYNC_REQ__(payload);
    }

    const token = root.__DRPY_TOKEN__ || "";
    const xhr = new XMLHttpRequest();
    xhr.open("POST", "/req", false);
    xhr.setRequestHeader("Content-Type", "application/json");
    if (token) xhr.setRequestHeader("X-Drpy-Token", token);
    xhr.send(JSON.stringify(payload));
    if (xhr.status >= 200 && xhr.status < 300) {
      return JSON.parse(xhr.responseText);
    }
    return { code: xhr.status || 0, headers: {}, content: "" };
  }

  function req(url, opts) {
    const res = syncHttp(url, opts);
    return {
      code: res.code || 0,
      headers: res.headers || {},
      content: typeof res.content === "string" ? res.content : "",
    };
  }

  function request(url, opts, isPost) {
    const o = Object.assign({}, opts || {});
    if (isPost) o.method = "POST";
    if (!o.headers) o.headers = {};
    if (o.postType === "form" && o.data && typeof o.data === "object") {
      o.body = stringifyObj(o.data);
      o.headers["Content-Type"] = "application/x-www-form-urlencoded";
    }
    const r = req(url, o);
    if (o.withHeaders) {
      return JSON.stringify(Object.assign({ body: r.content }, r.headers));
    }
    return r.content;
  }

  function post(url, opts) {
    return request(url, opts, true);
  }

  // ───────────────────────── DOM 与 drpy2 选择器引擎（pdfa / pdfh / pd） ─────────────────────────

  function parseHtmlDoc(html) {
    if (typeof html !== "string") return null;
    if (typeof root.__DRPY_PARSE_HTML__ === "function") {
      return root.__DRPY_PARSE_HTML__(html);
    }
    if (typeof DOMParser !== "undefined") {
      const wrapped = /^\s*<(?:!doctype|html|head|body)\b/i.test(html)
        ? html
        : "<html><body>" + html + "</body></html>";
      return new DOMParser().parseFromString(wrapped, "text/html");
    }
    return null;
  }

  function querySegment(container, rawSeg) {
    let seg = String(rawSeg || "").trim();
    if (!seg || !container) return [];

    // 排除语法：sel--exclude1--exclude2
    const excludeParts = seg.split("--");
    seg = excludeParts[0].trim();
    const excludes = excludeParts.slice(1).map((x) => x.trim()).filter(Boolean);

    // 索引语法：:eq(n) 或 :lt(n) 或 :gt(n) 或 ,n
    let eqIdx = null;
    let ltIdx = null;
    let gtIdx = null;

    const eqMatch = seg.match(/:eq\((-?\d+)\)\s*$/);
    if (eqMatch) {
      eqIdx = parseInt(eqMatch[1], 10);
      seg = seg.slice(0, eqMatch.index).trim();
    } else {
      const ltMatch = seg.match(/:lt\((\d+)\)\s*$/);
      if (ltMatch) {
        ltIdx = parseInt(ltMatch[1], 10);
        seg = seg.slice(0, ltMatch.index).trim();
      } else {
        const gtMatch = seg.match(/:gt\((\d+)\)\s*$/);
        if (gtMatch) {
          gtIdx = parseInt(gtMatch[1], 10);
          seg = seg.slice(0, gtMatch.index).trim();
        }
      }
    }

    // 尾逗号索引 `a,0`（drpy 常见简写）
    if (eqIdx === null && /,-?\d+$/.test(seg)) {
      const m = seg.match(/,(-?\d+)$/);
      eqIdx = parseInt(m[1], 10);
      seg = seg.slice(0, m.index).trim();
    }

    let nodes = [];
    if (!seg) {
      nodes = [container];
    } else if (seg === "body" && container.body) {
      nodes = [container.body];
    } else {
      try {
        // 如果当前容器自身匹配（部分规则对单节点片段再次选自身）
        if (container.nodeType === 1 && typeof container.matches === "function" && container.matches(seg)) {
          const inner = Array.from(container.querySelectorAll(seg));
          nodes = inner.length > 0 ? inner : [container];
        } else {
          nodes = Array.from(container.querySelectorAll(seg));
        }
      } catch (_) {
        nodes = [];
      }
    }

    if (eqIdx !== null) {
      const idx = eqIdx < 0 ? nodes.length + eqIdx : eqIdx;
      nodes = idx >= 0 && idx < nodes.length ? [nodes[idx]] : [];
    } else if (ltIdx !== null) {
      nodes = nodes.slice(0, ltIdx);
    } else if (gtIdx !== null) {
      nodes = nodes.slice(gtIdx + 1);
    }

    if (excludes.length > 0) {
      nodes = nodes.map((n) => {
        const clone = n.cloneNode(true);
        for (const ex of excludes) {
          try {
            clone.querySelectorAll(ex).forEach((rm) => rm.remove());
          } catch (_) {}
        }
        return clone;
      });
    }
    return nodes;
  }

  function selectChain(doc, parts) {
    let current = [doc];
    for (const part of parts) {
      const next = [];
      for (const el of current) {
        const found = querySegment(el, part);
        for (const f of found) next.push(f);
      }
      current = next;
      if (current.length === 0) break;
    }
    return current;
  }

  function pdfa(html, parse) {
    if (!html || !parse) return [];
    const doc = parseHtmlDoc(html);
    if (!doc) return [];
    const candidates = String(parse).split("||").map((s) => s.trim()).filter(Boolean);
    for (const cand of candidates) {
      const parts = cand.split("&&").map((s) => s.trim()).filter(Boolean);
      const nodes = selectChain(doc, parts);
      if (nodes.length > 0) {
        return nodes.map((n) => n.outerHTML || "");
      }
    }
    return [];
  }

  function extractAttr(el, attrName) {
    if (!el) return "";
    const a = String(attrName || "Text").trim();
    if (a === "Text") {
      return (el.textContent || "").replace(/\s+/g, " ").trim();
    }
    if (a === "Html") {
      return el.innerHTML || "";
    }
    if (a === "OuterHtml") {
      return el.outerHTML || "";
    }
    // 支持属性候选：data-original||src
    const alts = a.split("||").map((x) => x.trim()).filter(Boolean);
    for (const alt of alts) {
      const v = el.getAttribute ? el.getAttribute(alt) : null;
      if (v !== null && v !== undefined && String(v).trim() !== "") {
        return String(v).trim();
      }
    }
    return "";
  }

  function pdfh(html, parse, baseUrl) {
    if (!html || !parse) return "";
    const doc = parseHtmlDoc(html);
    if (!doc) return "";
    // 顶层候选：用 `||` 分隔不同路径（但避免切开末尾属性里的 ||，先按整体分段）
    const parts = String(parse).split("&&").map((s) => s.trim()).filter(Boolean);
    if (parts.length === 0) return "";

    let attr = "Text";
    let selParts = parts;
    if (parts.length >= 2) {
      attr = parts[parts.length - 1];
      selParts = parts.slice(0, -1);
    }

    // 处理 selParts 最后一段如果是属性名且只有 1 段的情况
    const nodes = selectChain(doc, selParts);
    if (nodes.length === 0) return "";
    let val = extractAttr(nodes[0], attr);
    if (baseUrl && val && /^(src|href|data-|url|video-src)/i.test(attr)) {
      val = urljoin(baseUrl, val);
    }
    return val;
  }

  function pd(html, parse, baseUrl) {
    const val = pdfh(html, parse);
    if (!val) return "";
    return urljoin(baseUrl || "", val);
  }

  function pdfl(html, parse, listText, listUrl, urlKey) {
    const arr = pdfa(html, parse);
    return arr.map((item) => {
      const t = pdfh(item, listText || "a&&Text");
      const u = pd(item, listUrl || "a&&href", urlKey || "");
      return t + "$" + u;
    });
  }

  // ───────────────────────── JSON 路径取值（支持数字下标如 response.3.docs） ─────────────────────────

  function getByPath(obj, pathStr) {
    if (!obj || !pathStr) return undefined;
    const segs = String(pathStr).split(".").filter(Boolean);
    let cur = obj;
    for (const seg of segs) {
      if (cur === null || cur === undefined) return undefined;
      if (Array.isArray(cur) && /^\d+$/.test(seg)) {
        cur = cur[parseInt(seg, 10)];
      } else {
        cur = cur[seg];
      }
    }
    return cur;
  }

  function evalJsonField(item, expr) {
    if (!expr) return "";
    if (expr.includes("+")) {
      return expr
        .split("+")
        .map((p) => {
          const t = p.trim();
          const v = getByPath(item, t);
          return v !== undefined && v !== null ? String(v) : t.replace(/^['"]|['"]$/g, "");
        })
        .join("");
    }
    const v = getByPath(item, expr.trim());
    return v !== undefined && v !== null ? String(v) : "";
  }

  // ───────────────────────── 简易内存 local 存储 ─────────────────────────

  const localStore = Object.create(null);
  const local = {
    get(rkey, key) {
      const k = String(rkey || "") + "::" + String(key || "");
      return localStore[k] ?? "";
    },
    set(rkey, key, val) {
      const k = String(rkey || "") + "::" + String(key || "");
      localStore[k] = String(val ?? "");
    },
    delete(rkey, key) {
      const k = String(rkey || "") + "::" + String(key || "");
      delete localStore[k];
    },
  };

  // ───────────────────────── drpy2 规则执行器 ─────────────────────────

  function parseRuleObject(scriptText) {
    // 尝试提取 `var rule = {...}`
    const fn = new Function(
      "PC_UA",
      "MOBILE_UA",
      "UC_UA",
      "IOS_UA",
      "urljoin",
      "base64Encode",
      "base64Decode",
      "md5",
      "local",
      "log",
      "print",
      scriptText + "\n;return typeof rule !== 'undefined' ? rule : null;"
    );
    const logs = [];
    const noopLog = (...a) => logs.push(a.join(" "));
    const r = fn(
      PC_UA,
      MOBILE_UA,
      UC_UA,
      IOS_UA,
      urljoin,
      base64Encode,
      base64Decode,
      md5,
      local,
      noopLog,
      noopLog
    );
    return r && typeof r === "object" ? r : null;
  }

  function runDrpyJsSnippet(code, env) {
    const body = code.replace(/^js:/i, "");
    const paramNames = Object.keys(env);
    const paramValues = paramNames.map((k) => env[k]);
    // 包装并返回可能被脚本重新赋值的变量（input / VOD / VODS / d）
    const wrapped =
      body +
      "\n;return { input: typeof input !== 'undefined' ? input : undefined, " +
      "VOD: typeof VOD !== 'undefined' ? VOD : undefined, " +
      "VODS: typeof VODS !== 'undefined' ? VODS : undefined, " +
      "d: typeof d !== 'undefined' ? d : undefined };";
    const fn = new Function(...paramNames, wrapped);
    return fn(...paramValues);
  }

  function buildDrpyEnv(rule, extra) {
    const host = String(rule.host || "").replace(/\/+$/, "");
    const headers = resolveHeaders(rule.headers || {});
    if (!headers["User-Agent"] && !headers["user-agent"]) {
      headers["User-Agent"] = MOBILE_UA;
    }
    const baseFetchParams = {
      headers: Object.assign({}, headers),
      timeout: Number(rule.timeout) || 10000,
      encoding: rule.encoding || "utf-8",
    };
    let capturedResult = null;
    const setResult = (res) => {
      capturedResult = res;
      return res;
    };
    const jsp = {
      pdfh: (h, p, b) => pdfh(h, p, b || host),
      pdfa: (h, p) => pdfa(h, p),
      pd: (h, p, b) => pd(h, p, b || host),
      pdfl: (h, p, lt, lu, uk) => pdfl(h, p, lt, lu, uk || host),
    };
    const env = Object.assign(
      {
        rule,
        HOST: host,
        RKEY: rule.title || "drpy",
        VERSION: "drpy2-anibox-1.0",
        PC_UA,
        MOBILE_UA,
        UC_UA,
        IOS_UA,
        fetch_params: JSON.parse(JSON.stringify(baseFetchParams)),
        rule_fetch_params: JSON.parse(JSON.stringify(baseFetchParams)),
        req,
        request: (u, o) => request(u, Object.assign({}, baseFetchParams, o || {}), false),
        fetch: (u, o) => request(u, Object.assign({}, baseFetchParams, o || {}), false),
        post: (u, o) => post(u, Object.assign({}, baseFetchParams, o || {})),
        pdfh: jsp.pdfh,
        pdfa: jsp.pdfa,
        pd: jsp.pd,
        pdfl: jsp.pdfl,
        jsp,
        urljoin,
        urljoin2: urljoin,
        base64Encode,
        base64Decode,
        md5,
        md5X: md5,
        stringify: stringifyObj,
        qs: { stringify: stringifyObj },
        local,
        log: () => {},
        print: () => {},
        setResult,
        setResult2: setResult,
        getProxyUrl: () => "",
        VOD: {},
        VODS: [],
        d: [],
      },
      extra || {}
    );
    return { env, getCaptured: () => capturedResult, host, baseFetchParams };
  }

  function buildSearchRequestUrl(rule, keyword) {
    const host = String(rule.host || "").replace(/\/+$/, "");
    let sUrl = String(rule.searchUrl || "").trim();
    if (!sUrl) return { url: "", isPost: false, postBody: "" };

    // 处理 `;post` / `;get` 后缀
    const semiParts = sUrl.split(";");
    let rawUrl = semiParts[0].trim();
    const isPost = semiParts.slice(1).some((p) => p.trim().toLowerCase() === "post");

    const kwEnc = encodeURIComponent(keyword);
    rawUrl = rawUrl.replace(/\*\*/g, kwEnc).replace(/fypage/g, "1");
    if (!/^https?:\/\//i.test(rawUrl)) {
      rawUrl = urljoin(host + "/", rawUrl);
    }

    let postBody = "";
    if (isPost && rawUrl.includes("#")) {
      const idx = rawUrl.indexOf("#");
      postBody = rawUrl.slice(idx + 1);
      rawUrl = rawUrl.slice(0, idx);
    }
    return { url: rawUrl, isPost, postBody, fullInput: sUrl.replace(/\*\*/g, kwEnc).replace(/fypage/g, "1") };
  }

  function normalizeSearchItems(arr, host) {
    const out = [];
    if (!Array.isArray(arr)) return out;
    for (const it of arr) {
      if (!it || typeof it !== "object") continue;
      const name = String(it.vod_name ?? it.title ?? "").trim();
      let id = String(it.vod_id ?? it.url ?? "").trim();
      if (!name || !id) continue;
      // 保留相对/ID；不做破坏性改写，detail 阶段统一按 detailUrl 拼装
      out.push({ vod_name: name, vod_id: id });
    }
    return out;
  }

  function drpySearch(rule, keyword) {
    let sRule = rule.搜索;
    if (!sRule || sRule === "*") sRule = rule.一级;
    if (!sRule) throw new Error("drpy 规则未配置搜索或一级解析规则");

    const reqInfo = buildSearchRequestUrl(rule, keyword);
    if (!reqInfo.url && !(typeof sRule === "string" && sRule.startsWith("js:"))) {
      throw new Error("drpy 规则缺少 searchUrl");
    }

    const host = String(rule.host || "").replace(/\/+$/, "");

    // 1) js: 搜索脚本
    if (typeof sRule === "string" && /^js:/i.test(sRule.trim())) {
      let inputUrl = reqInfo.fullInput;
      if (inputUrl && !/^https?:\/\//i.test(inputUrl)) {
        inputUrl = urljoin(host + "/", inputUrl);
      }
      const { env, getCaptured } = buildDrpyEnv(rule, {
        input: inputUrl,
        MY_URL: inputUrl,
        KEY: keyword,
        MY_PAGE: 1,
      });
      const ret = runDrpyJsSnippet(sRule.trim(), env);
      const list = getCaptured() || (Array.isArray(ret.VODS) && ret.VODS.length ? ret.VODS : ret.d);
      return normalizeSearchItems(list, host);
    }

    // 2) json: 搜索规则（例：`json:response.3.docs;gameName;game_screenshot;game_nick;room_id`）
    if (typeof sRule === "string" && /^json:/i.test(sRule.trim())) {
      const spec = sRule.trim().slice(5);
      const parts = spec.split(";").map((s) => s.trim());
      const listPath = parts[0] || "list";
      const titleKey = parts[1] || "vod_name";
      const urlKey = parts[4] || parts[3] || "vod_id";

      const { baseFetchParams } = buildDrpyEnv(rule);
      const fetchOpts = Object.assign({}, baseFetchParams);
      if (reqInfo.isPost) {
        fetchOpts.method = "POST";
        fetchOpts.body = reqInfo.postBody;
      }
      const bodyText = request(reqInfo.url, fetchOpts, reqInfo.isPost);
      const parsed = JSON.parse(bodyText);
      const arr = listPath ? getByPath(parsed, listPath) : parsed;
      if (!Array.isArray(arr)) return [];
      const out = [];
      for (const item of arr) {
        const name = evalJsonField(item, titleKey).trim();
        const id = evalJsonField(item, urlKey).trim();
        if (name && id) out.push({ vod_name: name, vod_id: id });
      }
      return out;
    }

    // 3) 标准 CSS `;` 分隔规则：`列表;标题;图片;描述;链接;内容`
    if (typeof sRule === "string") {
      const parts = sRule.split(";").map((s) => s.trim());
      const listSel = parts[0];
      const titleSel = parts[1] || "a&&Text";
      const urlSel = parts[4] || "a&&href";
      const { baseFetchParams } = buildDrpyEnv(rule);
      const fetchOpts = Object.assign({}, baseFetchParams);
      if (reqInfo.isPost) {
        fetchOpts.method = "POST";
        fetchOpts.body = reqInfo.postBody;
      }
      const html = request(reqInfo.url, fetchOpts, reqInfo.isPost);
      const nodes = pdfa(html, listSel);
      const out = [];
      for (const frag of nodes) {
        const name = pdfh(frag, titleSel, host).trim();
        let link = pdfh(frag, urlSel, host).trim();
        if (!name || !link) continue;
        if (!rule.detailUrl || !rule.detailUrl.includes("fyid")) {
          link = urljoin(host + "/", link);
        }
        out.push({ vod_name: name, vod_id: link });
      }
      return out;
    }

    return [];
  }

  function resolveDetailUrl(rule, vodId) {
    const id = String(vodId || "").trim();
    const host = String(rule.host || "").replace(/\/+$/, "");
    if (/^https?:\/\//i.test(id)) return id;
    const dUrl = String(rule.detailUrl || "").trim();
    if (dUrl) {
      if (dUrl.includes("fyid")) {
        const replaced = dUrl.replace(/fyid/g, id);
        return /^https?:\/\//i.test(replaced) ? replaced : urljoin(host + "/", replaced);
      }
    }
    return urljoin(host + "/", id);
  }

  function drpyDetail(rule, vodId) {
    const host = String(rule.host || "").replace(/\/+$/, "");
    const detailUrl = resolveDetailUrl(rule, vodId);
    const sec = rule.二级;

    // 1) 二级: '*'（直达播放页/直播间）
    if (sec === "*" || !sec) {
      const title = String(rule.title || "默认线路").trim() || "默认线路";
      return {
        vod_play_from: title,
        vod_play_url: "立即播放$" + detailUrl,
      };
    }

    // 2) 二级: 'js:...'
    if (typeof sec === "string" && /^js:/i.test(sec.trim())) {
      const { env, getCaptured } = buildDrpyEnv(rule, {
        input: detailUrl,
        MY_URL: detailUrl,
        VOD: { vod_id: vodId, vod_name: "", vod_play_from: "", vod_play_url: "" },
      });
      const ret = runDrpyJsSnippet(sec.trim(), env);
      const vod = getCaptured() || ret.VOD || env.VOD;
      if (!vod || !vod.vod_play_url) {
        throw new Error("drpy 二级脚本未产出 vod_play_url");
      }
      return {
        vod_play_from: String(vod.vod_play_from || rule.title || "线路1"),
        vod_play_url: String(vod.vod_play_url),
      };
    }

    // 3) 二级: { tabs, lists, ... } 对象声明
    if (typeof sec === "object") {
      const { baseFetchParams } = buildDrpyEnv(rule);
      const html = request(detailUrl, baseFetchParams, false);
      let tabNames = [];
      if (sec.tabs) {
        const tabNodes = pdfa(html, sec.tabs);
        tabNames = tabNodes.map((n, i) => pdfh(n, sec.tab_text || "body&&Text") || "线路" + (i + 1));
      }
      const listSel = String(sec.lists || "").trim();
      const playFrom = [];
      const playUrl = [];

      if (listSel) {
        const listCount = Math.max(tabNames.length, 1);
        for (let i = 0; i < listCount; i++) {
          const curSel = listSel.includes("#id") ? listSel.replace(/#id/g, String(i + 1)) : listSel;
          const items = pdfa(html, curSel);
          // 若 listSel 不含 #id 且多个 tab 共用同一组，避免重复抓取
          if (i > 0 && !listSel.includes("#id")) break;
          const eps = [];
          for (const frag of items) {
            const ename = pdfh(frag, sec.list_text || "a&&Text", detailUrl).trim();
            const eurl = pd(frag, sec.list_url || "a&&href", detailUrl).trim();
            if (eurl) eps.push((ename || "第" + (eps.length + 1) + "集") + "$" + eurl);
          }
          if (eps.length > 0) {
            playFrom.push(tabNames[i] || "线路" + (playFrom.length + 1));
            playUrl.push(eps.join("#"));
          }
        }
      }
      if (playUrl.length === 0) {
        throw new Error("drpy 详情页未解析到选集列表");
      }
      return {
        vod_play_from: playFrom.join("$$$"),
        vod_play_url: playUrl.join("$$$"),
      };
    }

    throw new Error("不支持的 drpy 二级规则形态");
  }

  function drpyPlay(rule, flag, id) {
    const host = String(rule.host || "").replace(/\/+$/, "");
    const headers = resolveHeaders(rule.headers || {});
    const lazy = rule.lazy;

    if (typeof lazy === "string" && /^js:/i.test(lazy.trim())) {
      const { env } = buildDrpyEnv(rule, {
        input: id,
        MY_URL: id,
        flag: flag || "",
      });
      const ret = runDrpyJsSnippet(lazy.trim(), env);
      const out = ret.input !== undefined ? ret.input : id;
      if (out && typeof out === "object") {
        return {
          url: out.url || id,
          parse: out.parse !== undefined ? out.parse : 0,
          jx: out.jx !== undefined ? out.jx : 0,
          header: out.header || headers,
        };
      }
      const u = String(out || id).trim();
      return {
        url: u,
        parse: isDirectMediaUrl(u) ? 0 : rule.sniffer ? 1 : 0,
        jx: 0,
        header: headers,
      };
    }

    const u = String(id || "").trim();
    const needsSniff = !isDirectMediaUrl(u) && (Boolean(rule.sniffer) || Boolean(rule.play_parse));
    return {
      url: u,
      parse: needsSniff ? 1 : 0,
      jx: 0,
      header: headers,
    };
  }

  // ───────────────────────── CatVod Open JS 独立模块回退支持 ─────────────────────────

  async function runCatVodModule(scriptText, task) {
    // 把简单的 ES Module `export default ...` 转换成可求值表达式
    let code = String(scriptText || "");
    if (/\bexport\s+default\b/.test(code)) {
      code = code
        .replace(/^\s*import\s+[^;]+;?\s*$/gm, "")
        .replace(/\bexport\s+default\b/, "var __CAT_EXPORT__ =");
    }
    const baseEnv = {
      req: async (u, o) => req(u, o),
      local,
      PC_UA,
      MOBILE_UA,
      UC_UA,
      IOS_UA,
      base64Encode,
      base64Decode,
      md5,
      urljoin,
      log: () => {},
    };
    const names = Object.keys(baseEnv);
    const vals = names.map((k) => baseEnv[k]);
    const fn = new Function(
      ...names,
      code +
        "\n;if (typeof __JS_SPIDER__ !== 'undefined') return __JS_SPIDER__;" +
        "\nif (typeof __CAT_EXPORT__ !== 'undefined') return __CAT_EXPORT__;" +
        "\nif (typeof __jsEvalReturn === 'function') return __jsEvalReturn();" +
        "\nreturn null;"
    );
    let mod = fn(...vals);
    if (typeof mod === "function") mod = mod();
    if (!mod || typeof mod !== "object") {
      throw new Error("脚本既不是 drpy var rule 规则，也未导出标准 CatVod 爬虫对象");
    }
    if (typeof mod.init === "function") {
      await mod.init({ ext: task.extParam || "" });
    }
    if (task.action === "search") {
      const raw = await mod.search(task.keyword || "", false, 1);
      const parsed = typeof raw === "string" ? JSON.parse(raw) : raw;
      return { ok: true, data: parsed && parsed.list ? parsed.list : [] };
    }
    if (task.action === "detail") {
      const raw = await mod.detail(task.vodId || "");
      const parsed = typeof raw === "string" ? JSON.parse(raw) : raw;
      const item = parsed && Array.isArray(parsed.list) ? parsed.list[0] : parsed;
      return { ok: true, data: item || {} };
    }
    if (task.action === "play") {
      const raw = await mod.play(task.flag || "", task.playId || "", []);
      const parsed = typeof raw === "string" ? JSON.parse(raw) : raw;
      return { ok: true, data: parsed || {} };
    }
    throw new Error("未知动作: " + task.action);
  }

  // ───────────────────────── 统一任务入口（供 Rust 同步/轮询调用） ─────────────────────────

  const tasks = Object.create(null);

  function executeSyncOrAsync(task) {
    const scriptText = String(task.script || "");
    const rule = parseRuleObject(scriptText);
    if (rule) {
      if (typeof rule.预处理 === "string" && /^js:/i.test(rule.预处理.trim())) {
        const { env } = buildDrpyEnv(rule);
        runDrpyJsSnippet(rule.预处理.trim(), env);
      }
      if (task.action === "search") {
        return { done: true, ok: true, data: drpySearch(rule, task.keyword || "") };
      }
      if (task.action === "detail") {
        return { done: true, ok: true, data: drpyDetail(rule, task.vodId || "") };
      }
      if (task.action === "play") {
        return { done: true, ok: true, data: drpyPlay(rule, task.flag || "", task.playId || "") };
      }
      return { done: true, ok: false, error: "未知动作: " + task.action };
    }

    // 非 drpy 声明规则：尝试按 CatVod Open JS 异步模块执行
    const id = String(task.id || Date.now());
    tasks[id] = { done: false };
    runCatVodModule(scriptText, task)
      .then((res) => {
        tasks[id] = Object.assign({ done: true }, res);
      })
      .catch((e) => {
        tasks[id] = { done: true, ok: false, error: String(e && e.message ? e.message : e) };
      });
    return { done: false, id };
  }

  root.__ANIBOX_DRPY__ = {
    start(task) {
      try {
        return executeSyncOrAsync(task);
      } catch (e) {
        return { done: true, ok: false, error: String(e && e.message ? e.message : e) };
      }
    },
    poll(id) {
      return tasks[id] || { done: true, ok: false, error: "任务不存在" };
    },
    // 导出纯工具供单元测试直接调用
    _internal: { md5, base64Encode, base64Decode, pdfa, pdfh, pd, urljoin },
  };
})(typeof globalThis !== "undefined" ? globalThis : window);
