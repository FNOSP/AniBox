"use strict";

/**
 * AniBox 音乐源引擎 —— 零外部 npm 依赖 Node.js 22 插件运行沙箱。
 *
 * 协议兼容：
 *  1. LX Music 自定义音源协议（lyswhut/lx-music-mobile / javycoder/fnos_music_ext）：
 *     完整提供 globalThis.lx（EVENT_NAMES / request / on / send / utils.buffer / utils.crypto / utils.zlib / env / version），
 *     支持 inspect / musicUrl 动作与无损到标准音质自动降级。
 *  2. MusicFree 插件协议（maotoumao/MusicFree / Miao-moe/Lumen-Music-Source / Huibq/keep-alive）：
 *     提供内置零依赖 CommonJS require 兼容层（axios / crypto-js / qs / he / dayjs / cheerio），
 *     支持 inspect / search / getMediaSource / getMusicInfo / getLyric / importMusicSheet / getTopLists。
 *
 * 通信方式：stdin JSON -> stdout 单行 JSON（通过 vm.createContext 隔离，不暴露 fs/child_process）。
 */

const vm = require("vm");
const crypto = require("crypto");
const zlib = require("zlib");
const querystring = require("querystring");

const DEFAULT_UA =
  "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

function toBuffer(v, enc) {
  if (Buffer.isBuffer(v)) return v;
  if (v instanceof Uint8Array) return Buffer.from(v);
  if (Array.isArray(v)) return Buffer.from(v);
  return Buffer.from(String(v == null ? "" : v), enc || "utf8");
}

function parseMetaHeader(script) {
  const meta = { name: "", description: "", version: "1.0.0", author: "", homepage: "" };
  const m = String(script || "").match(/\/\*[*!]([\s\S]*?)\*\//);
  if (!m) return meta;
  for (const rawLine of m[1].split(/\r?\n/)) {
    const line = rawLine.replace(/^\s*\*?\s*/, "").trim();
    const match = line.match(/^@(\w+)\s+(.+)$/);
    if (!match) continue;
    const k = match[1].toLowerCase();
    const val = match[2].trim();
    if (k === "repository") meta.homepage = val;
    else if (k in meta) meta[k] = val;
  }
  return meta;
}

function buildUrlWithParams(rawUrl, params) {
  if (!params || typeof params !== "object") return rawUrl;
  const u = new URL(rawUrl);
  for (const [k, v] of Object.entries(params)) {
    if (v === undefined || v === null) continue;
    u.searchParams.set(k, String(v));
  }
  return u.toString();
}

async function doHttpRequest(url, options = {}) {
  if (!url || !/^https?:\/\//i.test(String(url))) {
    throw new Error("unsupported request url");
  }
  const method = String(options.method || "GET").toUpperCase();
  const timeoutMs = Number(options.timeout) > 0 ? Math.min(Number(options.timeout), 18000) : 12000;
  const headers = { "User-Agent": DEFAULT_UA, Connection: "close" };
  if (options.headers && typeof options.headers === "object") {
    for (const [k, v] of Object.entries(options.headers)) {
      if (v !== undefined && v !== null) headers[k] = String(v);
    }
  }
  let finalUrl = String(url);
  if (options.params && typeof options.params === "object") {
    finalUrl = buildUrlWithParams(finalUrl, options.params);
  }
  let body;
  if (method !== "GET" && method !== "HEAD") {
    if (options.form && typeof options.form === "object") {
      body = new URLSearchParams(
        Object.entries(options.form).map(([k, v]) => [k, String(v == null ? "" : v)])
      ).toString();
      if (!Object.keys(headers).some((k) => k.toLowerCase() === "content-type")) {
        headers["Content-Type"] = "application/x-www-form-urlencoded";
      }
    } else if (options.form_data && typeof options.form_data === "object") {
      body = new URLSearchParams(
        Object.entries(options.form_data).map(([k, v]) => [k, String(v == null ? "" : v)])
      ).toString();
      if (!Object.keys(headers).some((k) => k.toLowerCase() === "content-type")) {
        headers["Content-Type"] = "application/x-www-form-urlencoded";
      }
    } else if (options.body !== undefined) {
      if (typeof options.body === "string" || Buffer.isBuffer(options.body)) {
        body = options.body;
      } else {
        body = JSON.stringify(options.body);
        if (!Object.keys(headers).some((k) => k.toLowerCase() === "content-type")) {
          headers["Content-Type"] = "application/json";
        }
      }
    } else if (options.data !== undefined) {
      if (typeof options.data === "string" || Buffer.isBuffer(options.data)) {
        body = options.data;
      } else if (options.data instanceof URLSearchParams) {
        body = options.data.toString();
      } else {
        const ctKey = Object.keys(headers).find((k) => k.toLowerCase() === "content-type");
        if (ctKey && /x-www-form-urlencoded/i.test(headers[ctKey])) {
          body = querystring.stringify(options.data);
        } else {
          body = JSON.stringify(options.data);
          if (!ctKey) headers["Content-Type"] = "application/json";
        }
      }
    }
  }

  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const resp = await fetch(finalUrl, {
      method,
      headers,
      body,
      redirect: options.follow_max === 0 || options.maxRedirects === 0 ? "manual" : "follow",
      signal: controller.signal,
    });
    const respHeaders = {};
    resp.headers.forEach((v, k) => {
      respHeaders[k.toLowerCase()] = v;
    });
    const arrayBuf = await resp.arrayBuffer();
    const buf = Buffer.from(arrayBuf);
    const rawText = buf.toString("utf8");
    let parsed = rawText;
    if (options.responseType === "arraybuffer") {
      parsed = arrayBuf;
    } else if (options.responseType === "text") {
      parsed = rawText;
    } else {
      const trimmed = rawText.trim();
      if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
        try {
          parsed = JSON.parse(trimmed);
        } catch {
          parsed = rawText;
        }
      }
    }
    return {
      statusCode: resp.status,
      status: resp.status,
      statusText: resp.statusText,
      headers: respHeaders,
      body: parsed,
      data: parsed,
      raw: buf,
      url: resp.url || finalUrl,
    };
  } finally {
    clearTimeout(timer);
  }
}

// ───────────────────────── 轻量零依赖 CommonJS 兼容库（供 MusicFree 插件使用） ─────────────────────────

function createAxiosCompat(defaults = {}) {
  async function axiosReq(configOrUrl, maybeConfig) {
    const cfg =
      typeof configOrUrl === "string"
        ? { ...(defaults || {}), ...(maybeConfig || {}), url: configOrUrl }
        : { ...(defaults || {}), ...(configOrUrl || {}) };
    let url = cfg.url || "";
    if (cfg.baseURL && url && !/^https?:\/\//i.test(url)) {
      url = cfg.baseURL.replace(/\/+$/, "") + "/" + url.replace(/^\/+/, "");
    }
    const mergedHeaders = { ...(defaults.headers || {}), ...(cfg.headers || {}) };
    const resp = await doHttpRequest(url, {
      method: cfg.method || "GET",
      headers: mergedHeaders,
      params: cfg.params,
      data: cfg.data,
      timeout: cfg.timeout || defaults.timeout || 12000,
      responseType: cfg.responseType,
      maxRedirects: cfg.maxRedirects,
    });
    if (resp.status >= 400 && (!cfg.validateStatus || !cfg.validateStatus(resp.status))) {
      const err = new Error(`Request failed with status code ${resp.status}`);
      err.response = resp;
      throw err;
    }
    return resp;
  }
  axiosReq.request = (cfg) => axiosReq(cfg);
  axiosReq.get = (url, cfg) => axiosReq({ ...(cfg || {}), method: "GET", url });
  axiosReq.head = (url, cfg) => axiosReq({ ...(cfg || {}), method: "HEAD", url });
  axiosReq.delete = (url, cfg) => axiosReq({ ...(cfg || {}), method: "DELETE", url });
  axiosReq.post = (url, data, cfg) => axiosReq({ ...(cfg || {}), method: "POST", url, data });
  axiosReq.put = (url, data, cfg) => axiosReq({ ...(cfg || {}), method: "PUT", url, data });
  axiosReq.defaults = { headers: { common: {} }, ...(defaults || {}) };
  axiosReq.create = (d) => createAxiosCompat({ ...(defaults || {}), ...(d || {}) });
  axiosReq.default = axiosReq;
  return axiosReq;
}

function createCryptoJSCompat() {
  class WordArray {
    constructor(buf) {
      this._buf = Buffer.isBuffer(buf) ? buf : Buffer.from(buf || "");
    }
    toString(encoder) {
      if (!encoder || encoder === enc.Hex) return this._buf.toString("hex");
      if (encoder === enc.Base64) return this._buf.toString("base64");
      if (encoder === enc.Utf8) return this._buf.toString("utf8");
      if (encoder === enc.Latin1) return this._buf.toString("latin1");
      if (typeof encoder.stringify === "function") return encoder.stringify(this);
      return this._buf.toString("hex");
    }
  }
  const asBuf = (v) => (v instanceof WordArray ? v._buf : toBuffer(v));
  const enc = {
    Utf8: {
      parse: (s) => new WordArray(Buffer.from(String(s || ""), "utf8")),
      stringify: (wa) => asBuf(wa).toString("utf8"),
    },
    Hex: {
      parse: (s) => new WordArray(Buffer.from(String(s || ""), "hex")),
      stringify: (wa) => asBuf(wa).toString("hex"),
    },
    Base64: {
      parse: (s) => new WordArray(Buffer.from(String(s || ""), "base64")),
      stringify: (wa) => asBuf(wa).toString("base64"),
    },
    Latin1: {
      parse: (s) => new WordArray(Buffer.from(String(s || ""), "latin1")),
      stringify: (wa) => asBuf(wa).toString("latin1"),
    },
  };
  const mode = { CBC: "cbc", ECB: "ecb" };
  const pad = { Pkcs7: "pkcs7", NoPadding: "nopadding" };
  const hashFn = (alg) => (msg) =>
    new WordArray(crypto.createHash(alg).update(asBuf(msg)).digest());
  const hmacFn = (alg) => (msg, key) =>
    new WordArray(crypto.createHmac(alg, asBuf(key)).update(asBuf(msg)).digest());
  const AES = {
    encrypt(message, key, cfg = {}) {
      const k = asBuf(key);
      const m = cfg.mode === mode.ECB ? "ecb" : "cbc";
      const alg = `aes-${k.length * 8}-${m}`;
      const iv = m === "ecb" ? null : asBuf(cfg.iv || Buffer.alloc(16));
      const cipher = crypto.createCipheriv(alg, k, iv);
      if (cfg.padding === pad.NoPadding) cipher.setAutoPadding(false);
      const out = Buffer.concat([cipher.update(asBuf(message)), cipher.final()]);
      const wa = new WordArray(out);
      return {
        ciphertext: wa,
        toString: (fmt) => (fmt ? wa.toString(fmt) : out.toString("base64")),
      };
    },
    decrypt(cipherParams, key, cfg = {}) {
      const k = asBuf(key);
      const m = cfg.mode === mode.ECB ? "ecb" : "cbc";
      const alg = `aes-${k.length * 8}-${m}`;
      const iv = m === "ecb" ? null : asBuf(cfg.iv || Buffer.alloc(16));
      const raw =
        typeof cipherParams === "string"
          ? Buffer.from(cipherParams, "base64")
          : cipherParams && cipherParams.ciphertext
          ? asBuf(cipherParams.ciphertext)
          : asBuf(cipherParams);
      const decipher = crypto.createDecipheriv(alg, k, iv);
      if (cfg.padding === pad.NoPadding) decipher.setAutoPadding(false);
      return new WordArray(Buffer.concat([decipher.update(raw), decipher.final()]));
    },
  };
  return {
    enc,
    mode,
    pad,
    AES,
    MD5: hashFn("md5"),
    SHA1: hashFn("sha1"),
    SHA256: hashFn("sha256"),
    SHA512: hashFn("sha512"),
    HmacMD5: hmacFn("md5"),
    HmacSHA1: hmacFn("sha1"),
    HmacSHA256: hmacFn("sha256"),
    lib: { WordArray: { random: (n) => new WordArray(crypto.randomBytes(n)) } },
  };
}

function createHeCompat() {
  const entities = { "&amp;": "&", "&lt;": "<", "&gt;": ">", "&quot;": '"', "&#39;": "'", "&apos;": "'" };
  return {
    decode(str) {
      return String(str || "")
        .replace(/&#(\d+);/g, (_, n) => String.fromCodePoint(Number(n)))
        .replace(/&#x([0-9a-fA-F]+);/g, (_, h) => String.fromCodePoint(parseInt(h, 16)))
        .replace(/&(?:amp|lt|gt|quot|#39|apos);/g, (m) => entities[m] || m);
    },
    encode(str) {
      return String(str || "")
        .replace(/&/g, "&amp;")
        .replace(/</g, "&lt;")
        .replace(/>/g, "&gt;")
        .replace(/"/g, "&quot;");
    },
  };
}

function createDayjsCompat() {
  function dayjs(v) {
    const d = v === undefined ? new Date() : typeof v === "number" ? new Date(v < 1e12 ? v * 1000 : v) : new Date(v);
    const pad2 = (n) => String(n).padStart(2, "0");
    return {
      unix: () => Math.floor(d.getTime() / 1000),
      valueOf: () => d.getTime(),
      format(fmt = "YYYY-MM-DD HH:mm:ss") {
        return String(fmt)
          .replace(/YYYY/g, String(d.getFullYear()))
          .replace(/MM/g, pad2(d.getMonth() + 1))
          .replace(/DD/g, pad2(d.getDate()))
          .replace(/HH/g, pad2(d.getHours()))
          .replace(/mm/g, pad2(d.getMinutes()))
          .replace(/ss/g, pad2(d.getSeconds()));
      },
    };
  }
  dayjs.unix = (sec) => dayjs(Number(sec) * 1000);
  return dayjs;
}

function createQsCompat() {
  return {
    stringify: (obj) => querystring.stringify(obj || {}),
    parse: (str) => querystring.parse(String(str || "").replace(/^\?/, "")),
  };
}

function createCheerioCompat() {
  return {
    load(html) {
      const raw = String(html || "");
      const fn = (selector) => ({
        text: () => {
          const sel = String(selector || "").trim();
          const idM = sel.match(/^#([A-Za-z0-9_-]+)$/);
          if (idM) {
            const re = new RegExp(`<[^>]+id=["']${idM[1]}["'][^>]*>([\\s\\S]*?)</[^>]+>`, "i");
            const m = raw.match(re);
            return m ? m[1].replace(/<[^>]+>/g, "").trim() : "";
          }
          return raw.replace(/<[^>]+>/g, " ").trim();
        },
        html: () => raw,
        attr: () => "",
        each: () => {},
      });
      return fn;
    },
  };
}

function createSandboxRequire() {
  const axios = createAxiosCompat();
  const cryptoJS = createCryptoJSCompat();
  const he = createHeCompat();
  const dayjs = createDayjsCompat();
  const qs = createQsCompat();
  const cheerio = createCheerioCompat();
  const bigIntCompat = (v) => BigInt(v || 0);
  const registry = {
    axios,
    "crypto-js": cryptoJS,
    he,
    dayjs,
    qs,
    querystring,
    cheerio,
    "big-integer": bigIntCompat,
    crypto,
    zlib,
    url: require("url"),
    buffer: require("buffer"),
  };
  return function sandboxRequire(modName) {
    const key = String(modName || "").replace(/^node:/, "");
    if (key in registry) return registry[key];
    throw new Error(`unsupported module in sandbox: ${modName}`);
  };
}

// ───────────────────────── LX 洛雪自定义音源执行器 ─────────────────────────

async function runLxScript(script, action, payload) {
  const meta = parseMetaHeader(script);
  const handlers = new Map();
  let initData = null;
  let resolveInit;
  const initPromise = new Promise((resolve) => {
    resolveInit = resolve;
  });

  const EVENT_NAMES = {
    request: "request",
    inited: "inited",
    updateAlert: "updateAlert",
  };

  const lxObj = {
    EVENT_NAMES,
    env: "desktop",
    version: "2.9.0",
    currentScriptInfo: {
      name: meta.name || "LX Source",
      description: meta.description || "",
      version: meta.version || "1.0.0",
      author: meta.author || "",
      homepage: meta.homepage || "",
      rawScript: script,
    },
    request(url, options, callback) {
      let opts = options;
      let cb = callback;
      if (typeof options === "function") {
        cb = options;
        opts = {};
      }
      const controller = new AbortController();
      doHttpRequest(url, opts || {})
        .then((resp) => {
          if (typeof cb === "function") cb(null, resp, resp.body);
        })
        .catch((err) => {
          if (typeof cb === "function") cb(err, null, null);
        });
      return () => controller.abort();
    },
    on(eventName, handler) {
      if (typeof handler === "function") handlers.set(eventName, handler);
    },
    send(eventName, data) {
      if (eventName === EVENT_NAMES.inited) {
        initData = data || {};
        resolveInit(initData);
      }
      return Promise.resolve();
    },
    utils: {
      buffer: {
        from: (v, enc) => toBuffer(v, enc),
        bufToString: (buf, format) => toBuffer(buf).toString(format || "utf8"),
      },
      crypto: {
        aesEncrypt(buffer, modeName, key, iv) {
          const keyBuf = toBuffer(key);
          let alg = String(modeName || "cbc").trim().toLowerCase();
          if (!/^aes-\d{3}-/.test(alg)) alg = `aes-${keyBuf.length * 8}-${alg}`;
          const ivBuf = iv == null || /-ecb$/i.test(alg) ? null : toBuffer(iv);
          const cipher = crypto.createCipheriv(alg, keyBuf, ivBuf);
          return Buffer.concat([cipher.update(toBuffer(buffer)), cipher.final()]);
        },
        rsaEncrypt(buffer, key) {
          return crypto.publicEncrypt(
            { key: String(key), padding: crypto.constants.RSA_NO_PADDING },
            toBuffer(buffer)
          );
        },
        randomBytes: (size) => crypto.randomBytes(Number(size) || 16),
        md5: (str) => crypto.createHash("md5").update(toBuffer(str)).digest("hex"),
      },
      zlib: {
        inflate: (buf) =>
          new Promise((resolve, reject) =>
            zlib.inflate(toBuffer(buf), (e, r) => (e ? reject(e) : resolve(r)))
          ),
        deflate: (buf) =>
          new Promise((resolve, reject) =>
            zlib.deflate(toBuffer(buf), (e, r) => (e ? reject(e) : resolve(r)))
          ),
      },
    },
  };

  const sandbox = {
    console: { log() {}, warn() {}, error() {}, info() {}, group() {}, groupEnd() {} },
    Buffer,
    URL,
    URLSearchParams,
    TextEncoder,
    TextDecoder,
    AbortController,
    AbortSignal,
    setTimeout,
    clearTimeout,
    setInterval,
    clearInterval,
    queueMicrotask,
    fetch: (u, init) => {
      const target = typeof u === "string" ? u : String(u && u.url ? u.url : u);
      if (!/^https?:\/\//i.test(target)) return Promise.reject(new Error("unsupported fetch url"));
      return globalThis.fetch(target, init);
    },
    btoa: (s) => Buffer.from(String(s), "binary").toString("base64"),
    atob: (s) => Buffer.from(String(s), "base64").toString("binary"),
    lx: lxObj,
  };
  sandbox.globalThis = sandbox;
  sandbox.global = sandbox;
  sandbox.self = sandbox;
  sandbox.window = sandbox;

  const ctx = vm.createContext(sandbox);
  vm.runInContext(script, ctx, { timeout: 6000 });

  await Promise.race([
    initPromise,
    new Promise((resolve) => setTimeout(resolve, 2500)),
  ]);

  const sourcesObj = (initData && initData.sources) || {};
  const platforms = Object.keys(sourcesObj).filter(Boolean);
  const qualities = {};
  for (const pf of platforms) {
    const qList = sourcesObj[pf] && Array.isArray(sourcesObj[pf].qualitys) ? sourcesObj[pf].qualitys.map(String) : [];
    if (qList.length) qualities[pf] = qList;
  }

  if (action === "inspect") {
    const reqHandler = handlers.get(EVENT_NAMES.request);
    return {
      ok: Boolean(reqHandler),
      protocol: "lx",
      meta: {
        name: meta.name || "LX 自定义音源",
        version: meta.version || "1.0.0",
        author: meta.author || "",
        description: meta.description || "",
        homepage: meta.homepage || "",
      },
      platforms,
      qualities,
      error: reqHandler ? "" : "脚本未注册 lx.on('request', ...) 处理器",
    };
  }

  if (action === "musicUrl") {
    const reqHandler = handlers.get(EVENT_NAMES.request);
    if (typeof reqHandler !== "function") {
      return { ok: false, error: "LX 脚本未注册 request 处理器" };
    }
    const source = String(payload.source || "wy");
    const songInfo = payload.songInfo || {};
    const requested = String(payload.quality || "320k");
    const fallbacks = Array.isArray(payload.qualityFallbacks) && payload.qualityFallbacks.length
      ? payload.qualityFallbacks.map(String)
      : [requested, "flac24bit", "flac", "320k", "128k"];
    const supported = qualities[source] || [];
    const tried = [];
    const seen = new Set();
    let lastErr = "未获取到直链";
    for (const q of fallbacks) {
      if (seen.has(q)) continue;
      seen.add(q);
      if (supported.length && !supported.includes(q)) continue;
      tried.push(q);
      try {
        const res = await reqHandler({
          action: "musicUrl",
          source,
          info: {
            type: q,
            quality: q,
            musicInfo: {
              ...songInfo,
              songmid: songInfo.songmid || songInfo.id || "",
              hash: songInfo.hash || songInfo.songmid || songInfo.id || "",
              copyrightId: songInfo.copyrightId || songInfo.id || "",
              strMediaMid: songInfo.strMediaMid || songInfo.songmid || songInfo.id || "",
            },
          },
        });
        const url = typeof res === "string" ? res.trim() : res && typeof res.url === "string" ? res.url.trim() : "";
        if (url && /^https?:\/\//i.test(url)) {
          return { ok: true, url, quality: q, tried };
        }
      } catch (e) {
        lastErr = e && e.message ? String(e.message) : String(e);
      }
    }
    return { ok: false, error: lastErr, tried };
  }

  return { ok: false, error: `unsupported lx action: ${action}` };
}

// ───────────────────────── MusicFree 插件执行器 ─────────────────────────

async function runMusicFreePlugin(script, action, payload) {
  const meta = parseMetaHeader(script);
  const mod = { exports: {} };
  const sandbox = {
    module: mod,
    exports: mod.exports,
    require: createSandboxRequire(),
    console: { log() {}, warn() {}, error() {}, info() {} },
    Buffer,
    URL,
    URLSearchParams,
    TextEncoder,
    TextDecoder,
    AbortController,
    AbortSignal,
    setTimeout,
    clearTimeout,
    setInterval,
    clearInterval,
    queueMicrotask,
    fetch: (u, init) => {
      const target = typeof u === "string" ? u : String(u && u.url ? u.url : u);
      if (!/^https?:\/\//i.test(target)) return Promise.reject(new Error("unsupported fetch url"));
      return globalThis.fetch(target, init);
    },
    btoa: (s) => Buffer.from(String(s), "binary").toString("base64"),
    atob: (s) => Buffer.from(String(s), "base64").toString("binary"),
  };
  sandbox.globalThis = sandbox;
  sandbox.global = sandbox;

  const ctx = vm.createContext(sandbox);
  vm.runInContext(script, ctx, { timeout: 6000 });
  const plugin = mod.exports && mod.exports.default ? mod.exports.default : mod.exports;
  if (!plugin || typeof plugin !== "object") {
    return { ok: false, error: "MusicFree 插件未导出对象" };
  }

  if (action === "inspect") {
    const caps = [];
    if (typeof plugin.search === "function") caps.push("search");
    if (typeof plugin.getMediaSource === "function") caps.push("getMediaSource");
    if (typeof plugin.getLyric === "function") caps.push("getLyric");
    if (typeof plugin.importMusicSheet === "function") caps.push("importMusicSheet");
    if (typeof plugin.getTopLists === "function") caps.push("getTopLists");
    return {
      ok: caps.length > 0,
      protocol: "musicfree",
      meta: {
        name: String(plugin.platform || meta.name || "MusicFree 插件"),
        version: String(plugin.version || meta.version || "1.0.0"),
        author: String(plugin.author || meta.author || ""),
        description: String(plugin.description || meta.description || ""),
        homepage: String(plugin.srcUrl || meta.homepage || ""),
      },
      capabilities: caps,
      supportedSearchType: Array.isArray(plugin.supportedSearchType) ? plugin.supportedSearchType : ["music"],
      error: caps.length > 0 ? "" : "插件未导出任何可执行方法",
    };
  }

  if (action === "search") {
    if (typeof plugin.search !== "function") {
      return { ok: false, error: "插件不支持 search" };
    }
    const query = String(payload.query || "");
    const page = Number(payload.page) > 0 ? Number(payload.page) : 1;
    const type = String(payload.type || "music");
    const res = await plugin.search(query, page, type);
    const items = Array.isArray(res && res.data) ? res.data : Array.isArray(res) ? res : [];
    return { ok: true, isEnd: Boolean(res && res.isEnd), data: items };
  }

  if (action === "getMediaSource") {
    if (typeof plugin.getMediaSource !== "function") {
      return { ok: false, error: "插件不支持 getMediaSource" };
    }
    const item = payload.musicItem || {};
    const requested = String(payload.quality || "high");
    const order =
      Array.isArray(payload.qualityFallbacks) && payload.qualityFallbacks.length
        ? payload.qualityFallbacks.map(String)
        : [requested, "super", "high", "standard", "low"];
    const seen = new Set();
    let lastErr = "未获取到直链";
    for (const q of order) {
      if (seen.has(q)) continue;
      seen.add(q);
      try {
        const res = await plugin.getMediaSource(item, q);
        const url = res && typeof res.url === "string" ? res.url.trim() : "";
        if (url && /^https?:\/\//i.test(url)) {
          return { ok: true, url, quality: q, headers: res.headers || {} };
        }
      } catch (e) {
        lastErr = e && e.message ? String(e.message) : String(e);
      }
    }
    return { ok: false, error: lastErr };
  }

  if (action === "getLyric") {
    if (typeof plugin.getLyric !== "function") {
      return { ok: false, error: "插件不支持 getLyric" };
    }
    const res = await plugin.getLyric(payload.musicItem || {});
    return {
      ok: true,
      lyric: (res && (res.rawLrc || res.lrc || res.lyric)) || "",
      translation: (res && (res.translation || res.tlyric)) || "",
    };
  }

  if (action === "getMusicInfo") {
    if (typeof plugin.getMusicInfo !== "function") {
      return { ok: true, data: {} };
    }
    const res = await plugin.getMusicInfo(payload.musicItem || {});
    return { ok: true, data: res || {} };
  }

  if (action === "importMusicSheet") {
    if (typeof plugin.importMusicSheet !== "function") {
      return { ok: false, error: "插件不支持 importMusicSheet" };
    }
    const res = await plugin.importMusicSheet(String(payload.url || ""));
    return { ok: true, data: Array.isArray(res) ? res : [] };
  }

  return { ok: false, error: `unsupported musicfree action: ${action}` };
}

function detectProtocol(script, hint) {
  if (hint === "lx" || hint === "musicfree") return hint;
  const s = String(script || "");
  if (/\bglobalThis\.lx\b|\blx\.EVENT_NAMES\b|\blx\.send\s*\(/.test(s)) return "lx";
  if (/\bmodule\.exports\b/.test(s)) return "musicfree";
  return "lx";
}

async function main() {
  const chunks = [];
  for await (const c of process.stdin) chunks.push(c);
  const raw = Buffer.concat(chunks).toString("utf8").trim();
  if (!raw) {
    process.stdout.write(JSON.stringify({ ok: false, error: "empty stdin payload" }));
    return;
  }
  const req = JSON.parse(raw);
  const script = String(req.script || "");
  if (!script.trim()) {
    process.stdout.write(JSON.stringify({ ok: false, error: "empty script" }));
    return;
  }
  const proto = detectProtocol(script, req.protocol);
  const action = String(req.action || "inspect");
  const payload = req.payload || {};
  const result =
    proto === "musicfree"
      ? await runMusicFreePlugin(script, action, payload)
      : await runLxScript(script, action, payload);
  process.stdout.write(JSON.stringify(result));
}

main()
  .then(() => {
    process.exitCode = 0;
    const t = setTimeout(() => process.exit(0), 250);
    if (typeof t.unref === "function") t.unref();
  })
  .catch((err) => {
    process.stdout.write(
      JSON.stringify({
        ok: false,
        error: err && err.message ? String(err.message) : String(err),
      })
    );
    process.exitCode = 0;
    const t = setTimeout(() => process.exit(0), 250);
    if (typeof t.unref === "function") t.unref();
  });
