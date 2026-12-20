#!/usr/bin/env node
/**
 * [lc-1561] 自建弹幕接口（danmu_api）客户端 —— **由主仓库 danmuApi.ts 原样转译**，
 * 业务逻辑一字未改（tsc CommonJS 产物 + 4 行 require 改指向 ./danmu-api-deps.cjs 桩）。
 *
 * 为什么转译而不是重写：这个客户端有 1500 行、包含「多地址故障转移/精确匹配核验/
 * 系列记忆/未标季条目核验」等大量实测磨出来的细节（文件里几十处 lc-* 注释记录着
 * 真实踩坑：石纪元S2 错季、MyGO 日文名 vs 中文名、renren 只有 1 条…）。重写必然
 * 丢细节且日后无法与主仓库同步；转译则天然对齐 —— 主仓库改完重新跑一次脚本即可。
 *
 * 重新生成方式（主仓库更新后）：
 *   cd D:/GitHub/Fntv-Plus && npx tsc --target ES2020 --module CommonJS \n *     --moduleResolution node --skipLibCheck --outDir <tmp> src/main/common/danmuApi.ts
 *   然后把产物头部的 4 行 require 按本文件顶部注释改指向 ./danmu-api-deps.cjs。
 */
'use strict';
"use strict";
var __createBinding = (this && this.__createBinding) || (Object.create ? (function(o, m, k, k2) {
    if (k2 === undefined) k2 = k;
    var desc = Object.getOwnPropertyDescriptor(m, k);
    if (!desc || ("get" in desc ? !m.__esModule : desc.writable || desc.configurable)) {
      desc = { enumerable: true, get: function() { return m[k]; } };
    }
    Object.defineProperty(o, k2, desc);
}) : (function(o, m, k, k2) {
    if (k2 === undefined) k2 = k;
    o[k2] = m[k];
}));
var __setModuleDefault = (this && this.__setModuleDefault) || (Object.create ? (function(o, v) {
    Object.defineProperty(o, "default", { enumerable: true, value: v });
}) : function(o, v) {
    o["default"] = v;
});
var __importStar = (this && this.__importStar) || (function () {
    var ownKeys = function(o) {
        ownKeys = Object.getOwnPropertyNames || function (o) {
            var ar = [];
            for (var k in o) if (Object.prototype.hasOwnProperty.call(o, k)) ar[ar.length] = k;
            return ar;
        };
        return ownKeys(o);
    };
    return function (mod) {
        if (mod && mod.__esModule) return mod;
        var result = {};
        if (mod != null) for (var k = ownKeys(mod), i = 0; i < k.length; i++) if (k[i] !== "default") __createBinding(result, mod, k[i]);
        __setModuleDefault(result, mod);
        return result;
    };
})();
var __importDefault = (this && this.__importDefault) || function (mod) {
    return (mod && mod.__esModule) ? mod : { "default": mod };
};
Object.defineProperty(exports, "__esModule", { value: true });
exports.ID_PREFIX = void 0;
exports.ID_PREFIX_ALL = void 0;
exports.isSelfHostedSource = isSelfHostedSource;
exports.isActive = isActive;
exports.isEnabledButInvalid = isEnabledButInvalid;
exports.selfHostedSourceLabel = selfHostedSourceLabel;
exports.isValidBase = isValidBase;
exports.consumeLastFailReason = consumeLastFailReason;
exports.normalizeTitle = normalizeTitle;
exports.splitSeason = splitSeason;
exports.exactMatchTier = exactMatchTier;
exports.extractEpisodeTitle = extractEpisodeTitle;
exports.autoFetch = autoFetch;
exports.candidates = candidates;
exports.fetchById = fetchById;
exports.fetchByIds = fetchByIds;
exports.testConnection = testConnection;
exports.diagnose = diagnose;
exports.parsePrefixedId = parsePrefixedId;
exports.parsePrefixedAllIds = parsePrefixedAllIds;
const http = __importStar(require("http"));
const https = __importStar(require("https"));
const net = __importStar(require("net"));
const tls = __importStar(require("tls"));
const dns = __importStar(require("dns"));
const os = __importStar(require("os"));
const fs = __importStar(require("fs"));
const path = __importStar(require("path"));
const { app: electron_1_app } = require("./danmu-api-deps.cjs");
const electron_1 = { app: electron_1_app };
const _deps_logger = require("./danmu-api-deps.cjs").logger;
const logger_1 = { default: _deps_logger };
const fnConfig = require("./danmu-api-deps.cjs").fnConfig;
const proxyAgent_1 = require("./danmu-api-deps.cjs");
const log = logger_1.default.component('danmuApi');
/**
 * [lc-1101] 自建弹幕接口（danmu_api）客户端 —— 弹幕【优选源】。
 *
 * 用户在 NAS/Docker 自部署 https://github.com/huangxd-/danmu_api （LogVar 弹幕API），
 * 它把哔哩/爱奇艺/优酷/腾讯/咪咕/360/人人等多个平台的弹幕聚合到同一集，密度显著高于
 * 本应用内置的「直连 B站 单源 + 阈值聚合」链路（实测《摇曳露营△ 第三季》第1话 3547 条）。
 *
 * 接入方式：不改 mpv Lua 的 HTTP/解析代码，只在 biliRunner 的三个入口前面挂一层优选——
 * 命中就把 danmu_api 的 XML 写到调用方给的同一个 out 路径、回同一份 JSON 契约
 * （`{ok,danmaku_count,source,title,...}`，即 Lua 侧的 BILI_INFO）；未命中返回 null，
 * 由调用方原样降级到内置 B站 链路。danmu_api 的 XML 就是 B站 兼容格式
 * `<i><d p="time,mode,size,color,ts,pool,uid,dbid">text</d></i>`，
 * 实测 3547/3547 条同时命中 Lua(parse.lua:212) 与 TS(biliDanmaku.ts:248) 两个解析器，
 * 因此解析/渲染/ASS 转换全链路零改动。
 *
 * 三条链路：搜索条目 → 取分集定位 episodeId → 拉弹幕 XML。
 * 不用官方更省事的一发命中接口 `/api/v2/fongmi/danmaku?name=&episode=`：实测它做宽松模糊匹配，
 * 搜「流浪地球2」会返回「悠久之翼2」这类完全不相干的条目（挂错弹幕比没弹幕更糟），
 * 且 episode=0 恒返回空数组。所以这里自己搜，并且**只认精确匹配**（主名归一化后完全相等、
 * 季号一致），不匹配一律判未命中 —— 模糊匹配留给内置 B站 链路，那条链路只查 B站、条目少（lc-1109）。
 * [lc-1220] 唯一例外：聚合源把第 N 季挂进「沧元图(2023)【国漫】from youku」这类不带季号的
 * 主条目是常态，一律拒收导致第二季起自建源恒未命中（S1 全中、S2+ 全降级，且 S2 的 B站
 * 候选常为 0 弹幕）。这类条目降级为「待核验」，由 pickVerifiedEpisode 用播放侧集标题
 * 核对服务端分集标题后才放行 —— 分集标题对不上仍拒收，防错配的初衷不变。
 */
/** 回给 Lua/渲染层的来源标识（menu.lua 直接把它当 src_label 显示） */
const SOURCE_LABEL = '自建源(danmu_api)';
/**
 * 某个 `meta.source` 是否出自本模块。
 * 供 biliDanmaku 校验磁盘缓存的来源，避免把 SOURCE_LABEL 字面量复制到第二个文件里
 * （复制必然导致日后改标签时两处不同步）。老缓存的 source 可能是 undefined/空串，一律判非自建源。
 */
function isSelfHostedSource(source) {
    return source === SOURCE_LABEL;
}
/** 候选列表里回填给 Lua 的伪 bvid 前缀：用户选定后据此把请求路由回本模块 */
exports.ID_PREFIX = 'dmapi:';
/** 一键聚合全部自建源候选的伪 bvid 前缀：`dmapi-all:animeId1:epId1,animeId2:epId2,...` */
exports.ID_PREFIX_ALL = 'dmapi-all:';
/** 多元聚合单次最多并发拉取的平台数量 */
const MULTI_AGGREGATE_MAX_PLATFORMS = 6;
/** 最多尝试几个搜索条目（每个条目要再打一次分集接口，服务端默认限流 3 次/分钟） */
const MAX_TRIES = 3;
/** 搜索/分集结果缓存 TTL：连播同番时不必每集重搜 */
const SEARCH_TTL = 10 * 60 * 1000;
const MAX_BODY = 32 * 1024 * 1024;
const searchCache = new Map();
const bangumiCache = new Map();
/** 开关 + 地址都合法才算「已配置」；否则一切调用直接短路，行为与接入前完全一致。 */
function isActive() {
    try {
        return fnConfig.getDanmuApiEnabled() && isValidBase(fnConfig.getDanmuApiBase());
    }
    catch (_) {
        return false;
    }
}
/** [lc-1226] 开了开关但地址没填/非法 —— 详情面板据此给出「去补地址」而不是笼统的「未启用」。 */
function isEnabledButInvalid() {
    try {
        return fnConfig.getDanmuApiEnabled() && !isValidBase(fnConfig.getDanmuApiBase());
    }
    catch (_) {
        return false;
    }
}
/** [lc-1226] 本模块回给上层的结果来源标识（详情面板据此判断「这条是不是自建源给的」）。 */
function selfHostedSourceLabel() {
    return SOURCE_LABEL;
}
/** 地址白名单式校验：只收 http(s)://主机[:端口][/前缀]，挡掉换行等非法字符（防拼出畸形请求）。 */
function isValidBase(base) {
    return /^https?:\/\/[a-z0-9._\-]+(:\d{1,5})?(\/[a-z0-9._\-/]*)?$/i.test(String(base || '').trim());
}
// ===================== [lc-1266] 多地址按序自动切换 =====================
// 用户网络环境会变（家里=局域网 192.168.x，学校=仅 Tailscale 100.66.x），单地址配置换个环境就
// 全部「socket hang up」。现在支持填多条地址（弹幕设置里每行一条），请求时从「上次连通的地址」
// 开始按序尝试：只有【传输层失败】（连接不上/被掐断/超时）才切下一个；服务端活着但回 4xx/5xx
// 不切换——那说明地址是对的、问题在请求参数（如 TOKEN 路径写错），切换只会掩盖真实错误。
/** 展示用：只留 host:port，隐藏路径里的 TOKEN 段（app.log 与面板都会显示这个）。 */
function hostOf(base) {
    try {
        return new URL(base).host;
    }
    catch (_) {
        return '(非法地址)';
    }
}
let activeBaseIdx = 0;
/** 最近一轮 failover 各地址的传输失败明细（host:port 已脱敏，无 TOKEN），供根因文案使用。 */
let lastFailoverErrors = '';
let lastFailReason = '';
/**
 * [lc-1637] 本轮 autoFetch 里，自建服务端**原始**返回的条目数峰值（`animes` 数组长度，
 * 尚未经 exactMatchTier 精确筛选）。用于区分「搜不到」的两种根因：
 *   =0  → 服务端一条都没有（真·未收录）；
 *   >0  → 有近名条目但全被「主名+季号完全一致」的精确匹配拒收。
 * 纯统计，不参与任何命中判定 —— 命中结果完全不受影响。
 */
let lastRawAnimeCount = 0;
/** 文本请求的 failover 包装：逐地址尝试，全部传输层失败时记录错误明细并返回 null。 */
async function httpTextFailover(pathWithQuery, timeoutMs) {
    const bases = fnConfig.getDanmuApiBases();
    if (!bases.length)
        return null;
    const errs = [];
    for (let n = 0; n < bases.length; n++) {
        const idx = (activeBaseIdx + n) % bases.length;
        const base = bases[idx];
        const t0 = Date.now();
        const p = await httpGetEx(`${base}${pathWithQuery}`, timeoutMs);
        const ms = Date.now() - t0;
        if (p.body !== null) {
            if (n > 0)
                log.info(`[danmuApi] 已切换到备用地址（第 ${idx + 1}/${bases.length} 个，${hostOf(base)}）`);
            activeBaseIdx = idx;
            return { body: p.body, host: hostOf(base), ms };
        }
        errs.push(`#${idx + 1} ${hostOf(base)} ${p.err || '连接失败'}(${ms}ms)`);
    }
    lastFailoverErrors = errs.join('；');
    return null;
}
/** JSON 请求的 failover 包装：在 httpTextFailover 之上做 JSON 解析（解析失败=该地址响应异常，试下一个）。 */
async function getJsonFailover(pathWithQuery, timeoutMs) {
    const r = await httpTextFailover(pathWithQuery, timeoutMs);
    if (!r) {
        lastFailReason = `服务地址全部不可达 —— ${lastFailoverErrors}（请检查 danmu_api 服务、网络/节点是否在线；可在 弹幕设置→自建弹幕接口 逐个「测试连接」）`;
        return null;
    }
    try {
        return { j: JSON.parse(r.body), host: r.host, ms: r.ms };
    }
    catch (e) {
        log.warn(`[danmuApi] JSON 解析失败: ${e?.message || e} | ${safeUrl(r.host + pathWithQuery)}`);
        lastFailReason = `服务有响应但返回的不是合法 JSON（${r.host}，HTTP 服务异常？）`;
        return null;
    }
}
/** 取走最近一次 autoFetch 失败的「人话根因」（读后即清）：biliRunner 把它放进弹幕来源详情 trace，
 *  MPV「B站弹幕配置」菜单的「① 自建弹幕接口」一行就能显示「地址不可达(socket hang up)」这类真原因，
 *  而不是笼统的「未命中」——对标「B站 Cookie 状态」那种一眼可判的状态展示。 */
function consumeLastFailReason() {
    const r = lastFailReason;
    lastFailReason = '';
    return r;
}
// ===================== HTTP =====================
/** [lc-1104] 日志脱敏：自建 danmu_api 的 TOKEN 是 base 的**路径**段（http://host:port/<TOKEN>），
 *  把完整 url 打进 app.log 等于将凭据摊在用户会转贴的日志里。只留 host + /api/… 尾段 + query。
 *  [lc-1115] 补漏：路径里没有 /api/ 时（诊断的「根路径应答」就是这种）原先会整段回显 = 直接印出 TOKEN，
 *  现在一律隐藏；工装 G 组专门盯这条。 */
function safeUrl(u) {
    try {
        const p = new URL(u);
        const i = p.pathname.indexOf('/api/');
        return p.host + (i >= 0 ? p.pathname.slice(i) : '/<路径前缀·已隐藏>') + p.search;
    }
    catch (_) {
        return '(非法地址)';
    }
}
/** GET 文本（内置超时 + 体积上限）；任何失败返回 null，绝不抛给调用方。 */
function httpGet(u, timeoutMs) {
    return httpGetEx(u, timeoutMs).then((p) => p.body);
}
/**
 * [lc-1115] 带归因的 GET：诊断套件要把「连不上」拆成 DNS / TCP / TLS / HTTP / 业务 五层，
 * 而旧 httpGet 把所有失败压成一个 null，用户侧只剩一句「连不上（地址/端口/防火墙/Docker 未运行？）」。
 * 失败不抛、不吞，一律结构化返回。
 */
function httpGetEx(u, timeoutMs, agent) {
    return new Promise((resolve) => {
        const t0 = Date.now();
        let done = false;
        // [lc-1116] 分段耗时：把「慢」拆成 dns / tcp / tls / 等首字节 四段，才知道慢在哪一段
        const mark = { lookup: 0, connect: 0, secure: 0, head: 0 };
        let sockDesc = '';
        let httpVer = '';
        let via = '';
        let dateH = '';
        let loc = '';
        let errRaw = '';
        const segOf = () => {
            const n = (v) => (v ? `${v}ms` : '-');
            return `dns=${n(mark.lookup)}`
                + ` tcp=${n(mark.connect ? mark.connect - (mark.lookup || 0) : 0)}`
                + ` tls=${n(mark.secure ? mark.secure - mark.connect : 0)}`
                + ` 首字节=${n(mark.head)} 总=${n(Date.now() - t0)}`;
        };
        const describeSocket = (s) => {
            if (!s)
                return 'socket=未建连';
            const parts = [`远端 ${s.remoteAddress || '?'}:${s.remotePort || '?'}`, `本地网口 ${s.localAddress || '?'}:${s.localPort || '?'}`];
            if (s.reused)
                parts.push('连接复用');
            if (s.authorizationError)
                parts.push(`证书错误=${s.authorizationError}`);
            try {
                const proto = typeof s.getProtocol === 'function' ? s.getProtocol() : '';
                if (proto)
                    parts.push(proto);
                const c = typeof s.getCipher === 'function' ? s.getCipher() : null;
                if (c?.name)
                    parts.push(`cipher=${c.name}`);
            }
            catch (_) { /* 非 TLS socket */ }
            return parts.join(' ');
        };
        const finish = (p) => {
            if (done)
                return;
            done = true;
            const dbg = `GET ${safeUrl(u)} → ${p.status || '--'} ${p.bytes || 0}B`
                + ` ｜ ${segOf()} ｜ ${sockDesc || 'socket=未建连'}`
                + (httpVer ? ` ｜ HTTP/${httpVer}` : '')
                + (p.server ? ` server=${p.server}` : '')
                + (via ? ` via=${via}` : '')
                + (dateH ? ` date=${dateH}` : '')
                + (loc ? ` location=${safeUrl(loc)}` : '')
                + (agent ? ` ｜ agent=${agent.constructor?.name || 'custom'}` : '')
                + (p.err ? ` ｜ err=${p.err}${errRaw ? ' (' + errRaw + ')' : ''}` : '');
            resolve({ body: null, status: 0, ms: Date.now() - t0, bytes: 0, err: '', server: '', ctype: '', errMsg: '', dbg, ...p });
        };
        let req;
        const opt = {};
        if (agent)
            opt.agent = agent;
        try {
            const mod = u.startsWith('https:') ? https : http;
            req = mod.get(u, opt, (res) => {
                mark.head = Date.now() - t0;
                const status = res.statusCode || 0;
                const head = (k) => {
                    const v = res.headers[k];
                    return Array.isArray(v) ? v.join(',') : String(v || '');
                };
                const server = head('server');
                const ctype = head('content-type');
                httpVer = String(res.httpVersion || '');
                via = head('via');
                dateH = head('date');
                loc = head('location');
                sockDesc = describeSocket(req.socket);
                if (status < 200 || status >= 300) {
                    // [lc-1115] 非 2xx 也要带回服务自报的原因：danmu_api 令牌错就是 401 + {"errorMessage":"Unauthorized"}，
                    // 光一个状态码分不出「令牌写错」和「端口上是别的服务」。只抽 errorMessage，不回显原始 body。
                    let raw = '';
                    res.on('data', (c) => { if (raw.length < 4096)
                        raw += c.toString('utf8'); });
                    res.on('end', () => {
                        let msg = '';
                        try {
                            const j = JSON.parse(raw);
                            msg = String(j.errorMessage || j.error || j.message || '').slice(0, 60);
                        }
                        catch (_) { /* 非 JSON（HTML 错误页等）不抽 */ }
                        log.warn(`[danmuApi] HTTP ${status}${msg ? ' ' + msg : ''} | ${safeUrl(u)}`);
                        finish({ status, err: '', server, ctype, errMsg: msg });
                    });
                    res.on('error', () => finish({ status, err: '', server, ctype }));
                    return;
                }
                const chunks = [];
                let size = 0;
                res.on('data', (c) => {
                    size += c.length;
                    if (size > MAX_BODY) {
                        log.warn(`[danmuApi] 响应超过 ${MAX_BODY} 字节上限，中断 | ${safeUrl(u)}`);
                        try {
                            res.destroy();
                        }
                        catch (_) { /* ignore */ }
                        finish({ status, err: 'ETOOLARGE', server, ctype });
                        return;
                    }
                    chunks.push(c);
                });
                res.on('end', () => {
                    const body = Buffer.concat(chunks).toString('utf8');
                    finish({ body, status, bytes: size, server, ctype });
                });
                res.on('error', (e) => {
                    errRaw = String(e?.message || e).slice(0, 120);
                    log.warn(`[danmuApi] 响应错误: ${e?.message || e}`);
                    finish({ status, err: String(e?.code || e?.message || 'STREAM_ERROR'), server, ctype });
                });
            });
        }
        catch (e) {
            errRaw = String(e?.message || e).slice(0, 120);
            log.warn(`[danmuApi] 请求构造失败: ${e?.message || e}`);
            finish({ err: String(e?.code || 'CONSTRUCT_FAILED') });
            return;
        }
        req.on('lookup', (e, address) => {
            mark.lookup = Date.now() - t0;
            if (e)
                errRaw = String(e.message || e).slice(0, 120);
            else
                sockDesc = `DNS 给出 ${address} ` + sockDesc;
        });
        req.on('connect', () => { mark.connect = Date.now() - t0; sockDesc = describeSocket(req.socket); });
        req.on('secureConnect', () => { mark.secure = Date.now() - t0; sockDesc = describeSocket(req.socket); });
        req.setTimeout(timeoutMs, () => {
            errRaw = `socket 空闲超 ${timeoutMs}ms 被销毁`;
            log.warn(`[danmuApi] 请求超时(${timeoutMs}ms) | ${safeUrl(u)}`);
            try {
                req.destroy();
            }
            catch (_) { /* ignore */ }
            finish({ err: 'ETIMEDOUT' });
        });
        req.on('error', (e) => {
            errRaw = String(e?.message || e).slice(0, 120);
            log.warn(`[danmuApi] 请求失败: ${e?.message || e} | ${safeUrl(u)}`);
            finish({ err: String(e?.code || e?.message || 'REQ_ERROR') });
        });
    });
}
async function getJson(u, timeoutMs) {
    const body = await httpGet(u, timeoutMs);
    if (!body)
        return null;
    try {
        return JSON.parse(body);
    }
    catch (e) {
        log.warn(`[danmuApi] JSON 解析失败: ${e?.message || e} | ${safeUrl(u)}`);
        return null;
    }
}
// ===================== 标题相关性 =====================
/**
 * 常见异体/繁简写法 → 统一字符。中文番名在聚合源里「身分/身份」「分/份」「里/裏」
 * 混用极普遍（实测主标题「…自己身为圣女」与源条目「…圣女的身分」判不相等）。
 * 只做**确定等价**的字符级替换，不做任何词义猜测；两个方向都映射到同一规范字，
 * 因此无论哪一侧用哪种写法都能归一。表按实际数据出现频率补充。
 */
const TITLE_VARIANT_MAP = {
    '份': '分', '裏': '里', '裡': '里', '臺': '台', '檯': '台',
    '為': '为', '與': '与', '這': '这', '說': '说', '們': '们',
    '個': '个', '隻': '只', '著': '着', '麼': '么', '處': '处',
    '衛': '卫', '髮': '发', '鬥': '斗', '啟': '启', '歷': '历',
};
function applyVariantMap(s) {
    return String(s || '').replace(/./g, (ch) => TITLE_VARIANT_MAP[ch] || ch);
}
/** 归一化番名：去年份/类型标签/来源后缀/包裹符号/装饰符，与 biliDanmaku.ts:32 的清洗口径一致并更激进。 */
function normalizeTitle(s) {
    return applyVariantMap(String(s || '')
        // NFKC 先把全角字母/数字/符号折成半角（全角「：」「１」等），再去标点才彻底
        .normalize('NFKC')
        .replace(/【[^】]*】/g, '')
        .replace(/[\[(（](?:19|20)\d{2}[\])）]/g, '')
        // 末尾「from <平台>」后缀必须锚定行尾、且不能用 \bfrom：标题以 ASCII 数字结尾时
        // （《流浪地球2》去年份后成「流浪地球2from 360」）数字与 f 之间无词边界，\b 会整段漏剥
        // （实测产出「流浪地球2from360」，精确匹配退化为前缀匹配）。锚定行尾也避免误伤片名含 From 的作品。
        .replace(/\s*from\s+[a-z0-9]+\s*$/i, '')
        .replace(/[『』「」〔〕《》〈〉""''（）()·:：!！?？,，.。、\-_—~～△▲★☆♥・\s]/g, ''))
        .toLowerCase();
}
/**
 * 剥「副标题」：只对含中日韩文字的标题生效，避免把 `Fate: Zero` 这类英文标题
 * 切到只剩 `fate` 造成跨作品误配。分隔符只认中文逗号/冒号与两侧带空格的破折号；
 * 首段至少 3 字才采用（`悬案 - 矢量` 首段仅 2 字不剥，交给 keywordCandidates 处理）。
 */
function stripSubtitle(s) {
    const raw = String(s || '').trim();
    if (!/[\u3400-\u9fff]/.test(raw))
        return raw;
    const m = raw.match(/[，,：:]|\s[-–—]\s/);
    if (!m || m.index <= 0)
        return raw;
    const head = raw.slice(0, m.index).trim();
    return head.length >= 3 ? head : raw;
}
function levenshtein(a, b) {
    const m = a.length, n = b.length;
    if (!m)
        return n;
    if (!n)
        return m;
    let prev = Array.from({ length: n + 1 }, (_, j) => j);
    for (let i = 1; i <= m; i++) {
        const cur = [i];
        for (let j = 1; j <= n; j++) {
            cur[j] = Math.min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (a[i - 1] === b[j - 1] ? 0 : 1));
        }
        prev = cur;
    }
    return prev[n];
}
/** 字符级 Dice（多重集）：对「改词换句」的同一作品比二元组更稳，实测长副标题差异下仍保留 0.67。 */
function diceUnigram(a, b) {
    if (!a || !b)
        return 0;
    const counts = new Map();
    for (const ch of a)
        counts.set(ch, (counts.get(ch) || 0) + 1);
    let common = 0;
    for (const ch of b) {
        const n = counts.get(ch) || 0;
        if (n > 0) {
            common++;
            counts.set(ch, n - 1);
        }
    }
    return (2 * common) / (a.length + b.length);
}
/**
 * 「续作数字尾缀」判定：《命运石之门》vs《命运石之门0》、《流浪地球》vs《流浪地球2》
 * 这类只差尾部数字/罗马数字的，是**不同作品**，包含/相似度层级一律拒收（季号由 splitSeason 处理）。
 */
function isSequelVariant(longer, shorter) {
    if (longer.length <= shorter.length)
        return false;
    if (longer.slice(0, shorter.length) !== shorter)
        return false;
    return /^[0-9ivxlcdm]+$/i.test(longer.slice(shorter.length));
}
/** 包含/前缀匹配（保守）：两串都 ≥4 字、长度比 ≥0.5，且不是「续作数字尾缀」。 */
function containmentMatch(a, b) {
    if (!a || !b)
        return false;
    const min = Math.min(a.length, b.length);
    const max = Math.max(a.length, b.length);
    if (min < 4 || min / max < 0.5)
        return false;
    const [longer, shorter] = a.length >= b.length ? [a, b] : [b, a];
    if (!longer.includes(shorter))
        return false;
    return !isSequelVariant(longer, shorter);
}
/**
 * 字符相似度（保守）：两串都 ≥5 字、长度比 ≥0.8、前 2 字相同、非续作数字尾缀，
 * 取 Levenshtein 相似度与字符 Dice 的较大值。阈值 0.8 —— 低于此值宁可判未命中
 * （挂错片比没弹幕更糟，lc-1109 原则不变）。
 */
const TITLE_SIM_THRESHOLD = 0.8;
function similarityScore(a, b) {
    if (!a || !b)
        return 0;
    const min = Math.min(a.length, b.length);
    const max = Math.max(a.length, b.length);
    if (min < 5 || min / max < 0.8)
        return 0;
    if (a.slice(0, 2) !== b.slice(0, 2))
        return 0;
    const [longer, shorter] = a.length >= b.length ? [a, b] : [b, a];
    if (isSequelVariant(longer, shorter))
        return 0;
    return Math.max(1 - levenshtein(a, b) / max, diceUnigram(a, b));
}
// 标题命中层级（越小越可信）：0 精确 → 1 去副标题 → 2 包含/前缀 → 3 字符相似度
const TITLE_MATCH_EXACT = 0;
const TITLE_MATCH_NO_SUBTITLE = 1;
const TITLE_MATCH_CONTAINS = 2;
const TITLE_MATCH_SIMILAR = 3;
function titleTierOf(q, c) {
    if (!q.name || !c.name)
        return null;
    if (q.name === c.name)
        return TITLE_MATCH_EXACT;
    if (q.main && c.main && q.main === c.main)
        return TITLE_MATCH_NO_SUBTITLE;
    if (containmentMatch(q.name, c.name) || containmentMatch(q.main, c.main))
        return TITLE_MATCH_CONTAINS;
    if (Math.max(similarityScore(q.name, c.name), similarityScore(q.main, c.main)) >= TITLE_SIM_THRESHOLD)
        return TITLE_MATCH_SIMILAR;
    return null;
}
/** 中文季号 → 数字（服务端实测只出现 一~十，多留两位防「十一」这类写法）。 */
const CN_NUM = { 一: 1, 二: 2, 三: 3, 四: 4, 五: 5, 六: 6, 七: 7, 八: 8, 九: 9, 十: 10 };
function seasonToInt(s) {
    const t = String(s || '').trim();
    if (/^\d+$/.test(t))
        return parseInt(t, 10);
    if (t.length === 1)
        return CN_NUM[t] || 0;
    if (t[0] === '十')
        return 10 + (CN_NUM[t[1]] || 0);
    if (t.endsWith('十'))
        return (CN_NUM[t[0]] || 0) * 10;
    return 0;
}
/**
 * 季号标记。实测服务端写法有「第一季」「第1季」「第3季」，另兼容 Season N / S0N。
 * 「最终季」这类非数字写法**不当季号**：留在主名里让精确匹配自然落空，比猜一个季号安全
 * （猜错就是挂错季的弹幕）。
 */
const SEASON_MARK_RE = /第\s*(0*\d{1,2}|[一二三四五六七八九十]{1,3})\s*[季部]|season\s*0*(\d{1,2})|\bs\s*0*(\d{1,2})\b/gi;
/** 拆「作品主名 + 季号」：季号写法多样，先剥季号再归一化，两边才在同一口径下可比。
 *  [lc-1302] 导出：弹弹play 候选准入档位（dandanplay.ts ddpTier）用同一口径比较主名与季号。 */
function splitSeason(raw) {
    let season = 0;
    const body = String(raw || '').replace(SEASON_MARK_RE, (_m, cn, en, sn) => {
        if (!season)
            season = seasonToInt(cn || en || sn);
        return ' ';
    });
    // main = 剥掉「逗号/冒号/破折号」后的主标题，供「去副标题」层级比较
    return { name: normalizeTitle(body), main: normalizeTitle(stripSubtitle(body)), season };
}
/**
 * 季号匹配档位（主名精确相等之后才轮到它，越小越优先）：
 * 0=候选季号与播放侧一致；1=播放侧没给季号而候选标了第一季；2=候选未标季号（服务端把整部合成一条，
 * 播放侧 S1/无季号时直接可用）；3=候选未标季号但播放侧明确要第 N 季(N>1)——需 pickVerifiedEpisode
 * 核对分集标题后才放行（这类合集条目 episodeNumber 常是全剧连续编号，直接按 ep 定位会挂到别的季）。
 */
const SEASON_TIER_EXACT = 0;
const SEASON_TIER_IMPLIED_FIRST = 1;
const SEASON_TIER_UNMARKED = 2;
/**
 * [lc-1220] 未标季条目 + 播放侧明确第 N 季(N>1)：不在 exactMatchTier 里直接判死，
 * 降级为「待核验」档——由 pickVerifiedEpisode 用播放侧集标题核对服务端分集标题后再放行
 * （分集标题对不上仍拒收）。放宽原因：聚合源（youku 等）把第 N 季挂进
 * 「沧元图(2023)【国漫】from youku」这类不带季号的主条目是常态，一刀切拒收导致
 * 第二季起自建源恒未命中（用户实机：S1 全中、S2+ 全降级内置 B站，S2 的 B站
 * 候选又全是 0 弹幕 → 观感"第二季彻底没弹幕"）。
 */
const SEASON_TIER_UNMARKED_VERIFY = 3;
/**
 * 自建源准入 = 标题多级匹配 + 季号一致。命中返回 `{titleTier, seasonTier}`，不匹配返回 null。
 *
 * 标题层级（高置信度优先，见 TITLE_MATCH_*）：
 *   0 精确相等 → 1 去副标题相等 → 2 包含/前缀 → 3 字符相似度（阈值 0.8）。
 * 仍然坚持「宁可漏，不可错」（lc-1109 实机挂错）：聚合源条目极密（查《悬案》返回 37 条，
 * 混着《探案新窍门》《李小龙悬案》《酱园弄·悬案》《悬案密码N》）。因此：
 *   - 包含/前缀要求两串都 ≥4 字、长度比 ≥0.5（「悬案」这类 2 字短名不会命中任何长条目）；
 *   - 相似度要求两串都 ≥5 字、长度比 ≥0.8、前 2 字相同、非「续作数字尾缀」；
 *   - 《命运石之门》vs《命运石之门0》、《流浪地球》vs《流浪地球2》由 isSequelVariant 拒收；
 *   - 排序先按 titleTier 再按 seasonTier，精确命中永远优先于模糊命中。
 * 内置 B站 链路（bili_danmaku.js）的模糊匹配行为不动。
 * 附带好处：`解说版`/`手语版`/`字幕助听版`/`独家专访` 等衍生条目主名不等且相似度低，仍自动落空。
 *
 * [lc-1220] 季号口径更新：want>1 且候选未标季号的条目不再一律拒收（返回
 * SEASON_TIER_UNMARKED_VERIFY），改由 pickVerifiedEpisode 核对分集标题后放行——
 * 前提是有集标题可核（epTitle 非空）；没有集标题时维持旧的拒收行为
 * （returnUnverified=false，搜到也是白搜，不如省掉一次分集请求）。
 */
function exactMatchTier(query, querySeason, candTitle, returnUnverified = false) {
    const q = splitSeason(query);
    const c = splitSeason(candTitle);
    // 标题多级匹配：精确 → 去副标题 → 包含/前缀 → 字符相似度（保守阈值）。
    // 命中层级随结果返回并写入 hit.titleTier，排序时高置信度优先。
    const titleTier = titleTierOf(q, c);
    if (titleTier === null)
        return null;
    const want = querySeason > 0 ? querySeason : q.season;
    let seasonTier;
    if (c.season > 0) {
        if (c.season === want)
            seasonTier = SEASON_TIER_EXACT;
        else if (want === 0 && c.season === 1)
            seasonTier = SEASON_TIER_IMPLIED_FIRST;
        else
            return null;
    }
    else if (want <= 1) {
        seasonTier = SEASON_TIER_UNMARKED;
    }
    else {
        // want>1 且候选未标季：仅在有集标题可核验时放行为「待核验」候选
        if (!returnUnverified)
            return null;
        seasonTier = SEASON_TIER_UNMARKED_VERIFY;
    }
    return { titleTier, seasonTier };
}
// ===================== 搜索 / 分集 =====================
/**
 * 搜索关键词候选：原始 title 优先，失败时回退到砍掉集标题后缀的首段。
 * ⚠️ 必须回退（lc-1101 实机实测）：播放侧传来的 title 是「番名 + 集标题」粘成的整串
 * （如「悬案 - : 矢量」），danmu_api 服务端的模糊搜索对这种整串**直接返回 0 条**，
 * 而砍成番名「悬案」能返回 37 条并含目标 —— 不回退就等于优选源恒未命中、白白降级。
 * 精确匹配下两轮都省不掉：整串那轮负责「番名自带副标题」的作品（「命运石之门 - 负荷领域的既视感」
 * 归一化剥掉「 - 」后正好等于服务端条目标题，砍成首段反而不匹配）；首段那轮负责集标题粘连的情况。
 */
function keywordCandidates(title) {
    const raw = String(title || '').trim();
    if (!raw)
        return [];
    const segs = raw.split(/\s*[-–—]\s*|\s*[:：]\s*/).map((s) => s.trim()).filter(Boolean);
    const head = segs[0] || '';
    return head && head !== raw ? [raw, head] : [raw];
}
/**
 * [lc-1220] 从播放侧标题里提取「本集标题」（核验未标季条目用）。
 *
 * 三种输入形态：
 *   MPV 整串   「番名 - : 集标题」/「番名 - S2E27: 集标题」（clean_bili_title 只剥 noTitle
 *              后缀，有真实副标题时保留）→ 取尾段；
 *   MPV 裸番名 「沧元图」（fnOS 未刮削副标题）→ 无集标题，返回 ''（拿番名去核验必全不匹配）；
 *   网页直传   「The Demon Hunter.S02E27」（fnOS 刮削的集名常自带 .SxxExx 尾缀）→ 剥掉尾缀。
 * 提取不出真实集标题一律返回 ''（宁可不核验，不拿垃圾串当比对材料）。
 */
function extractEpisodeTitle(title) {
    const raw = String(title || '').trim();
    if (!raw)
        return '';
    // 「番名 - [SxxExx][:] 集标题」/「番名: 集标题」：取最后一个分隔符之后的尾段。
    // 先剥「.SxxExx」集号尾缀（网页路径的刮削名形态），再按分隔符切。
    let s = raw.replace(/[.\s]*[Ss]\d{1,2}[Ee]\d{1,4}[.\s]*$/g, '').trim();
    let head = '';
    const dash = s.match(/^(.+?)\s*[-–—]\s*(?:[Ss]\d{1,2}[Ee]\d{1,4}\s*)?[:：]?\s*(.+)$/);
    const colon = dash ? null : s.match(/^(.+?)\s*[:：]\s*(.+)$/);
    if (dash || colon) {
        head = (dash || colon)[1].trim();
        s = (dash || colon)[2].trim();
    }
    if (!s || /^noTitle$/i.test(s))
        return '';
    // 尾段与首段/番名本身相同（裸番名形态）→ 无集标题
    if (normalizeEpTitle(s) === normalizeEpTitle(head || raw))
        return '';
    return s;
}
/** 归一化集标题：剥包裹符号/空白/常见前后缀装饰后比对，口径与 normalizeTitle 一致但保留集号语义。 */
function normalizeEpTitle(s) {
    return String(s || '')
        .replace(/【[^】]*】/g, '')
        .replace(/[『』「」〔〕《》〈〉""''（）()]/g, '')
        .replace(/第\s*(\d{1,4})\s*[话集期]/g, ' ')
        .replace(/[\s·:：!！?？,，.。、\-_—~～]+/g, '')
        .toLowerCase();
}
/** 搜索条目并只留精确匹配的（同作品多平台条目按季号档位排序，同档位优先 bilibili 源）。 */
async function searchAnimes(title, season, epTitle = '') {
    const cands = keywordCandidates(title);
    for (let i = 0; i < cands.length; i++) {
        const hits = await searchWithKeyword(cands[i], season, epTitle);
        if (hits.length) {
            if (i > 0) {
                log.info(`[danmuApi] 整串关键词无精确匹配，回退番名首段命中 | ${JSON.stringify(title)} → ${JSON.stringify(cands[i])} | ${hits.length} 条`);
            }
            return hits;
        }
    }
    return [];
}
async function searchWithKeyword(keyword, season, epTitle = '', timeoutMs = 12000, forceFresh = false) {
    const key = normalizeTitle(keyword);
    let animes = null;
    const cached = searchCache.get(key);
    if (!forceFresh && cached && Date.now() - cached.at < SEARCH_TTL) {
        animes = cached.val;
    }
    else {
        // [lc-1266] 传输层失败时 getJsonFailover 已写「人话根因」（各地址不可达明细），这里只记服务端业务错误
        const res = await getJsonFailover(`/api/v2/search/anime?keyword=${encodeURIComponent(keyword)}`, timeoutMs);
        const j = res ? res.j : null;
        if (!j || j.success === false || !Array.isArray(j.animes)) {
            if (j)
                log.warn(`[danmuApi] 搜索无结果或服务异常 | keyword=${keyword} err=${(j && j.errorMessage) || '无响应'}`);
            return [];
        }
        const list = j.animes;
        animes = list;
        searchCache.set(key, { at: Date.now(), val: list });
    }
    const hits = [];
    // [lc-1637] 记下服务端原始返回条目数峰值（未经精确筛选），供未命中时区分「服务端 0 条」vs「近名被拒收」。
    if (animes && animes.length > lastRawAnimeCount)
        lastRawAnimeCount = animes.length;
    for (const a of animes || []) {
        const id = Number(a && a.animeId);
        if (!id)
            continue;
        const animeTitle = String((a && a.animeTitle) || '');
        // 比对对象是**搜索关键词**而不是整串 title：整串常粘着集标题（「悬案 - : 矢量」），
        // 归一化后主名不可能相等，拿它比会把所有条目判空。
        // [lc-1220] 有集标题时允许「未标季条目」进候选（待核验档），由 pickVerifiedEpisode 兜底把关。
        const matched = exactMatchTier(keyword, season, animeTitle, !!epTitle);
        if (matched === null)
            continue;
        hits.push({
            animeId: id,
            animeTitle,
            episodeCount: Number((a && a.episodeCount) || 0),
            source: String((a && a.source) || ''),
            seasonTier: matched.seasonTier,
            // 标题命中层级（0 精确 / 1 去副标题 / 2 包含 / 3 相似度），排序与日志用
            titleTier: matched.titleTier,
        });
    }
    hits.sort((x, y) => {
        if (x.titleTier !== y.titleTier)
            return x.titleTier - y.titleTier;
        if (x.seasonTier !== y.seasonTier)
            return x.seasonTier - y.seasonTier;
        const bx = x.source === 'bilibili' ? 1 : 0;
        const by = y.source === 'bilibili' ? 1 : 0;
        return by - bx;
    });
    // 高置信度命中存在时，丢弃低置信度候选：精确/去副标题已命中，就没必要再拿
    // 「包含/相似度」候选去试（多平台重复条目仍保留，它们同层级）。这条是 lc-1109
    // 「防挂错」在新多级匹配下的最后一道闸。
    if (hits.length && hits[0].titleTier <= TITLE_MATCH_NO_SUBTITLE) {
        const best = hits[0].titleTier;
        return hits.filter((h) => h.titleTier === best);
    }
    return hits;
}
/** 取分集列表（带缓存），失败返回空数组。 */
async function episodesOf(animeId) {
    const key = String(animeId);
    const cached = bangumiCache.get(key);
    if (cached && Date.now() - cached.at < SEARCH_TTL)
        return cached.val;
    const res = await getJsonFailover(`/api/v2/bangumi/${animeId}`, 12000);
    const j = res ? res.j : null;
    const eps = j && j.bangumi && Array.isArray(j.bangumi.episodes) ? j.bangumi.episodes : [];
    bangumiCache.set(key, { at: Date.now(), val: eps });
    return eps;
}
/** 分集标题里兜底提集数（形如「【bilibili1】 第1话 下次去哪里呢」），episodeNumber 缺失时用。 */
function epFromTitle(t) {
    const m = String(t || '').match(/第\s*(\d{1,4})\s*[话集期]/);
    return m ? parseInt(m[1], 10) : 0;
}
/**
 * 在条目里定位目标集。ep<=0（电影/仅标题兜底）时只认「单集条目」，
 * 多集条目宁可判未命中也不瞎选第1集——挂错集的弹幕比没有弹幕更糟。
 */
async function pickEpisode(hit, ep) {
    const eps = await episodesOf(hit.animeId);
    if (!eps.length)
        return null;
    if (!(ep > 0)) {
        if (eps.length === 1 || hit.episodeCount === 1) {
            const e = eps[0];
            const id = Number(e && e.episodeId);
            return id ? { episodeId: id, episodeTitle: String((e && e.episodeTitle) || '') } : null;
        }
        return null;
    }
    for (const e of eps) {
        const id = Number(e && e.episodeId);
        if (!id)
            continue;
        const num = parseFloat(String((e && e.episodeNumber) ?? ''));
        if (num === ep || (isNaN(num) && epFromTitle(String((e && e.episodeTitle) || '')) === ep)) {
            return { episodeId: id, episodeTitle: String((e && e.episodeTitle) || '') };
        }
    }
    return null;
}
/**
 * [lc-1220] 未标季条目（SEASON_TIER_UNMARKED_VERIFY）的分集定位：episodeNumber 在这类
 * 合集条目里常是全剧连续编号（S1E1..S1E26, S2E1..S2E27 会被编成 1..53），按 ep 直接取
 * 会挂到别的季 —— 所以必须拿播放侧集标题与服务端分集标题比对定位。
 *
 * 匹配口径（防错挂优先于命中率）：
 *   1. 归一化后完全相等 → 命中；若有**多个**分集完全相等（同标题不同清晰度/分P），
 *      且其中一个的集号 === ep 则取它，否则歧义判未命中；
 *   2. 否则做包含匹配（播放侧集标题完整出现在分集标题里，如「东宁府的夏天：叁」⊂
 *      「【youku】 第69集 前传：东宁府的夏天 叁」）→ 唯一命中才算数，多个歧义判未命中；
 *   3. 都不行 → 判未命中。集号兜底已移除：合集条目集号跨季连续、语义不可信，
 *      标题核不上时用集号纯属猜（挂错比没弹幕更糟，lc-1109 同一原则）。
 */
async function pickVerifiedEpisode(hit, ep, epTitle) {
    const want = normalizeEpTitle(epTitle);
    if (!want)
        return null;
    const eps = await episodesOf(hit.animeId);
    const exact = [];
    const contains = [];
    for (const e of eps) {
        const id = Number(e && e.episodeId);
        if (!id)
            continue;
        const raw = String((e && e.episodeTitle) || '');
        const norm = normalizeEpTitle(raw);
        if (!norm)
            continue;
        const item = { episodeId: id, episodeTitle: raw };
        if (norm === want) {
            exact.push(item);
        }
        else if (norm.includes(want) && want.length >= 2) {
            contains.push(item);
        }
    }
    const decide = (list, how) => {
        if (!list.length)
            return null;
        if (list.length > 1) {
            // 平票：集号恰好等于 ep 的那个优先（同标题重发/分P 场景），仍不止一个则歧义拒收
            const byNum = list.filter((x) => x.episodeTitle && epFromTitle(x.episodeTitle) === ep);
            const picked = byNum.length === 1 ? byNum[0] : null;
            if (!picked) {
                log.info(`[danmuApi] [核验] ${how}命中 ${list.length} 个分集，歧义拒收 ep=${ep} | ${hit.animeTitle}`);
                return null;
            }
            return picked;
        }
        return list[0];
    };
    const byExact = decide(exact, '完全相等');
    if (byExact)
        return byExact;
    const byContains = decide(contains, '包含');
    if (byContains)
        return byContains;
    log.info(`[danmuApi] [核验] 未标季条目分集标题均不匹配（ep=${ep} epTitle=${JSON.stringify(epTitle)}）| ${hit.animeTitle}`);
    return null;
}
// ===================== 弹幕 XML =====================
const DM_ENTRY_RE = /<d\s[^>]*p="[^"]*"[^>]*>[\s\S]*?<\/d>/g;
/** 拉弹幕 XML 原文；返回 { body, count }（0 条或失败返回 null）。 */
async function fetchXmlText(episodeId) {
    const r = await httpTextFailover(`/api/v2/comment/${episodeId}?format=xml`, 30000);
    if (!r) {
        lastFailReason = `弹幕库拉取失败，服务地址全部不可达 —— ${lastFailoverErrors}`;
        return null;
    }
    const body = r.body;
    const count = (body.match(/<d\s/g) || []).length;
    if (count === 0) {
        log.warn(`[danmuApi] 弹幕 0 条 | episodeId=${episodeId}`);
        return null;
    }
    return { body, count };
}
/** 把多个 XML 正文按 `<d ...>...</d>` 条目级去重合并并流式分块落盘；支持 maxCount 等距采样上限。 */
function writeMergedXml(out, bodies, maxCount = 0) {
    const seen = new Set();
    let count = 0;
    const cap = Number(maxCount) > 0 ? Math.floor(Number(maxCount)) : 0;
    // 若设置了上限，按各平台总条数估算等距步长（保证每个平台都保留且均匀覆盖时间轴）
    let totalRaw = 0;
    if (cap > 0) {
        for (let i = 0; i < bodies.length; i++) {
            const matches = String(bodies[i] || '').match(/<d\s/g);
            totalRaw += matches ? matches.length : 0;
        }
    }
    const stride = (cap > 0 && totalRaw > cap) ? (totalRaw / cap) : 1;
    let seenRawIdx = 0;
    let nextPick = 0;
    let fd = -1;
    try {
        const dir = path.dirname(out);
        if (dir && !fs.existsSync(dir))
            fs.mkdirSync(dir, { recursive: true });
        fd = fs.openSync(out, 'w');
        fs.writeSync(fd, '<?xml version="1.0" encoding="UTF-8"?>\n<danmaku>\n', null, 'utf8');
        let chunk = [];
        let chunkBytes = 0;
        const flush = () => {
            if (!chunk.length)
                return;
            fs.writeSync(fd, chunk.join('\n') + '\n', null, 'utf8');
            chunk = [];
            chunkBytes = 0;
        };
        for (let i = 0; i < bodies.length; i++) {
            const body = String(bodies[i] || '');
            // 及时释放上游引用，让 GC 在处理下一个平台前可回收上一个大字符串
            bodies[i] = '';
            DM_ENTRY_RE.lastIndex = 0;
            let m;
            while ((m = DM_ENTRY_RE.exec(body)) !== null) {
                if (stride > 1) {
                    const keep = seenRawIdx >= Math.floor(nextPick);
                    seenRawIdx++;
                    if (!keep)
                        continue;
                    nextPick += stride;
                }
                const l = m[0].trim();
                if (!l || seen.has(l))
                    continue;
                seen.add(l);
                count++;
                chunk.push(l);
                chunkBytes += l.length;
                if (chunk.length >= 2000 || chunkBytes >= 262144)
                    flush();
                if (cap > 0 && count >= cap)
                    break;
            }
            if (cap > 0 && count >= cap)
                break;
        }
        flush();
        fs.writeSync(fd, '</danmaku>\n', null, 'utf8');
        fs.closeSync(fd);
        fd = -1;
        if (count === 0) {
            try { fs.unlinkSync(out); } catch (_) {}
        }
        return count;
    }
    catch (e) {
        if (fd >= 0) {
            try { fs.closeSync(fd); } catch (_) {}
        }
        log.warn(`[danmuApi] 写合并 XML 失败: ${e?.message || e} | out=${out}`);
        return 0;
    }
}
/** 写单个原始 XML 文件；成功返回 true。 */
function writeRawXml(out, body) {
    try {
        const dir = path.dirname(out);
        if (dir && !fs.existsSync(dir))
            fs.mkdirSync(dir, { recursive: true });
        fs.writeFileSync(out, body, 'utf8');
        return true;
    }
    catch (e) {
        log.warn(`[danmuApi] 写 XML 失败: ${e?.message || e} | out=${out}`);
        return false;
    }
}
/** 统一平台别名（`qiyi`→`iqiyi`、`bilibili1`→`bilibili`、`qq`→`tencent` 等）。 */
function normalizePlatformAlias(raw) {
    const s = String(raw || '').trim().toLowerCase();
    if (s.startsWith('bilibili') || s === 'bili')
        return 'bilibili';
    if (s === 'qiyi' || s === 'iqiyi')
        return 'iqiyi';
    if (s === 'qq' || s === 'tencent')
        return 'tencent';
    if (s === 'yk' || s === 'youku')
        return 'youku';
    if (s === 'mgtv' || s === 'mango')
        return 'mango';
    return s;
}
/** 归一化平台键（优先 source，其次标题尾缀 `from <plat>`），用于多元聚合按平台去重。 */
function platformKeyOf(hit) {
    const s = normalizePlatformAlias(hit && hit.source);
    if (s)
        return s;
    const m = String((hit && hit.animeTitle) || '').match(/from\s+([a-z0-9]+)/i);
    if (m && m[1])
        return normalizePlatformAlias(m[1]);
    return `id:${hit && hit.animeId}`;
}
/** 多元聚合按平台去重（支持平台白名单）：保留排序靠前的每个平台最优条目，最多 maxPlatforms 个。 */
function dedupeByPlatform(hits, maxPlatforms = MULTI_AGGREGATE_MAX_PLATFORMS, allowed = []) {
    const allowSet = Array.isArray(allowed) && allowed.length
        ? new Set(allowed.map(normalizePlatformAlias).filter(Boolean))
        : null;
    const seen = new Set();
    const out = [];
    for (const h of hits || []) {
        const k = platformKeyOf(h);
        if (allowSet && !allowSet.has(k))
            continue;
        if (seen.has(k))
            continue;
        seen.add(k);
        out.push(h);
        if (out.length >= maxPlatforms)
            break;
    }
    return out;
}
/** 拉弹幕 XML 并落盘（out 由调用方给定，路径安全校验在调用方）；0 条判未命中。 */
async function fetchXml(episodeId, out) {
    const r = await fetchXmlText(episodeId);
    if (!r)
        return 0;
    return writeRawXml(out, r.body) ? r.count : 0;
}
/** sim 恒为 1：自建源只收精确匹配，网页「来源详情」显示的匹配相似度因此总是 100%；
 *  用户手选条目那条路径没有相似度概念，传 null（面板显示「—」）。 */
function okResult(count, title, matchedTitle, sim, aggregatedFrom) {
    return {
        ok: true,
        danmaku_count: count,
        source: SOURCE_LABEL,
        title: matchedTitle || title,
        matched_title: matchedTitle || undefined,
        aggregated_from: aggregatedFrom || null,
        sim,
        bvid: null,
        cid: null,
        season_id: null,
        epid: null,
    };
}
const MEM_VERSION = 1;
const MEM_MAX = 300;
let memLoaded = false;
const seriesMem = new Map();
function memFile() {
    return path.join(electron_1.app.getPath('userData'), 'danmu-api-mem.json');
}
function loadMem() {
    if (memLoaded)
        return;
    memLoaded = true;
    try {
        const raw = fs.readFileSync(memFile(), 'utf-8');
        const data = JSON.parse(raw);
        if (data && data.version === MEM_VERSION && data.series && typeof data.series === 'object') {
            for (const [k, v] of Object.entries(data.series)) {
                if (v && Number(v.animeId))
                    seriesMem.set(k, v);
            }
        }
    }
    catch { /* 不存在/损坏 → 空表（version 变更自然失效） */ }
}
function saveMem() {
    try {
        const entries = [...seriesMem.entries()].sort((a, b) => b[1].ts - a[1].ts).slice(0, MEM_MAX);
        seriesMem.clear();
        for (const [k, v] of entries)
            seriesMem.set(k, v);
        fs.mkdirSync(path.dirname(memFile()), { recursive: true });
        fs.writeFileSync(memFile(), JSON.stringify({ version: MEM_VERSION, series: Object.fromEntries(seriesMem) }, null, 2));
    }
    catch (e) {
        log.warn('[danmuApi] 写匹配记忆失败:', e.message);
    }
}
function recallSeries(key) {
    if (!key)
        return null;
    loadMem();
    return seriesMem.get(key) || null;
}
function rememberSeries(key, hit) {
    if (!key || !Number(hit.animeId))
        return;
    loadMem();
    seriesMem.set(key, {
        animeId: Number(hit.animeId),
        animeTitle: hit.animeTitle,
        episodeCount: Number(hit.episodeCount) || 0,
        source: hit.source,
        seasonTier: hit.seasonTier,
        ts: Date.now(),
    });
    saveMem();
}
async function autoFetch(title, ep, out, season = 0, epTitle = '', seriesKey = '', altTitle = '') {
    if (!isActive())
        return null;
    lastFailReason = '';
    lastRawAnimeCount = 0; // [lc-1637] 每轮 autoFetch 归零，只统计本轮各关键词搜索里服务端返回的条目数峰值
    try {
        // [lc-1220] MPV 链路只传整串 title（「番名 - S2E27: 集标题」，Lua 侧 clean_bili_title
        // 保留真实副标题），调用方没给 epTitle 时从尾段提取；网页链路已显式传 item.title。
        // 提取结果与搜索首段（番名本身）相同时视为无集标题（title 就是裸番名的形态），
        // 拿番名当集标题去核验必然全不匹配，还白耗一次分集请求。
        let verifyTitle = epTitle;
        if (!verifyTitle) {
            const ex = extractEpisodeTitle(title);
            const head = keywordCandidates(title).slice(-1)[0] || '';
            verifyTitle = (ex && normalizeEpTitle(ex) !== normalizeEpTitle(head)) ? ex : '';
        }
        // [lc-1254] 系列记忆命中：单源模式下直接复用条目定位分集；
        // 多元聚合模式下跳过单条记忆短路，改走 searchCache 命中的同作品多平台条目集合，
        // 保证连播下一集仍能同时聚合腾讯/B站/优酷/爱奇艺等多平台官方弹幕。
        const multiAggregate = typeof fnConfig.getDanmuMultiAggregate === 'function'
            ? fnConfig.getDanmuMultiAggregate()
            : true;
        const mem = multiAggregate ? null : recallSeries(seriesKey);
        if (mem) {
            const memHit = {
                animeId: mem.animeId, animeTitle: mem.animeTitle,
                episodeCount: mem.episodeCount, source: mem.source, seasonTier: mem.seasonTier,
            };
            const e = mem.seasonTier === SEASON_TIER_UNMARKED_VERIFY
                ? await pickVerifiedEpisode(memHit, ep, verifyTitle)
                : await pickEpisode(memHit, ep);
            if (e) {
                const count = await fetchXml(e.episodeId, out);
                if (count > 0) {
                    log.info(`[danmuApi] ✅ 记忆命中 | ${mem.animeTitle} · ${e.episodeTitle || ('第' + ep + '集')} | ${count} 条 (series=${seriesKey.slice(0, 8)}…)`);
                    return okResult(count, title, mem.animeTitle, 1);
                }
            }
            log.info(`[danmuApi] 记忆条目未取到第 ${ep} 集有效弹幕 → 走正常搜索 | ${mem.animeTitle}`);
        }
        const hits = await searchAnimes(title, season, verifyTitle);
        if (!hits.length && altTitle) {
            // [lc-1262] 备用搜索词：弹弹play 解析出的标题常是日文原名（「BanG Dream! It`s MyGO!!!!!」），
            // 而自建源多按中文名收录（「迷途之子!!!!!」）→ 主标题精确匹配必然落空。
            // fnOS 通过 force-media-title 注入的中文原名就在 altTitle 里，用它再试一轮。
            log.info(`[danmuApi] 主标题未命中，改用 fnOS 原标题重试 | alt=${altTitle}`);
            const altHits = await searchAnimes(altTitle, season, '');
            if (altHits.length) {
                log.info(`[danmuApi] ✅ fnOS 原标题命中 ${altHits.length} 个条目 | alt=${altTitle}`);
                hits.push(...altHits);
            }
        }
        if (!hits.length) {
            // [lc-1265] 干净词强刷重试：自建服务端对每个关键词要现场聚合多平台上游，偶发单轮
            // 超时/空回（石纪元S2 实机：12:00 整轮未命中，同一关键词稍后重试即精确命中 5 条第二季
            // 条目）。只强刷干净词（番名首段/alt，绕过本地缓存），不重放整串脏词；8s 短超时防拖慢降级。
            const cleanKws = [...new Set([
                    ...keywordCandidates(title).slice(1),
                    ...(altTitle ? [altTitle] : []),
                ].map((k) => k.trim()).filter(Boolean))];
            if (cleanKws.length) {
                log.info(`[danmuApi] 首轮未命中 → 干净词强刷重试 | ${JSON.stringify(cleanKws)}`);
                for (const kw of cleanKws) {
                    hits.push(...await searchWithKeyword(kw, season, verifyTitle, 8000, true));
                }
            }
        }
        if (!hits.length) {
            // [lc-1266] 给弹幕面板的人话根因：地址不可达时 getJsonFailover 已写过，这里只补「服务正常但没匹配上」
            if (!lastFailReason) {
                // [lc-1637] 把「搜不到」拆成两种根因，别再用一句「近名条目被拒收」把「服务端压根 0 条」也糊过去
                // （lc-1635 实测《佐佐木与文鸟小哔》就是 success=true / animes=0，服务端一条都没有）。
                lastFailReason = lastRawAnimeCount > 0
                    ? `自建源有 ${lastRawAnimeCount} 条近名条目，但均未通过「标题+季号」匹配（精确/去副标题/包含/相似度均未达阈值，已拒收防挂错片）；可换源或手动匹配`
                    : '自建源未收录该条目（服务端 0 条结果）；可换源或等自建源补源';
            }
            log.info(`[danmuApi] 未命中（无精确匹配条目）→ 降级内置B站(模糊匹配) | title=${title} ep=${ep} season=${season}${altTitle ? ' alt=' + altTitle : ''}`);
            return null;
        }
        if (multiAggregate) {
            const allowedPlatforms = typeof fnConfig.getDanmuMultiPlatforms === 'function'
                ? fnConfig.getDanmuMultiPlatforms()
                : [];
            const maxCount = typeof fnConfig.getDanmuMultiMaxCount === 'function'
                ? fnConfig.getDanmuMultiMaxCount()
                : 50000;
            const selected = dedupeByPlatform(hits, MULTI_AGGREGATE_MAX_PLATFORMS, allowedPlatforms);
            const pickedEntries = [];
            for (const hit of selected) {
                const e = hit.seasonTier === SEASON_TIER_UNMARKED_VERIFY
                    ? await pickVerifiedEpisode(hit, ep, verifyTitle)
                    : await pickEpisode(hit, ep);
                if (!e) {
                    log.info(`[danmuApi] [多元聚合] 条目无第 ${ep} 集，跳过 | ${hit.animeTitle}`);
                    continue;
                }
                pickedEntries.push({ hit, e, pkey: platformKeyOf(hit) });
            }
            if (pickedEntries.length) {
                const fetched = await Promise.all(pickedEntries.map(async (item) => {
                    const xmlRes = await fetchXmlText(item.e.episodeId);
                    return { ...item, xmlRes };
                }));
                const usable = fetched.filter((x) => x.xmlRes && x.xmlRes.count > 0);
                if (usable.length) {
                    const primary = usable[0];
                    if (seriesKey)
                        rememberSeries(seriesKey, primary.hit);
                    if (usable.length === 1 && !(maxCount > 0 && primary.xmlRes.count > maxCount)) {
                        if (writeRawXml(out, primary.xmlRes.body)) {
                            const agg = `${primary.pkey}(${primary.xmlRes.count})`;
                            log.info(`[danmuApi] ✅ 多元聚合命中单平台 | ${primary.hit.animeTitle} · ${agg} | ${primary.xmlRes.count} 条`);
                            return okResult(primary.xmlRes.count, title, primary.hit.animeTitle, 1, agg);
                        }
                    }
                    else {
                        const merged = writeMergedXml(out, usable.map((u) => u.xmlRes.body), maxCount);
                        if (merged > 0) {
                            const agg = usable.map((u) => `${u.pkey}(${u.xmlRes.count})`).join('+');
                            log.info(`[danmuApi] ✅ 多元聚合命中 ${usable.length} 平台 | ${primary.hit.animeTitle} | ${agg} → 去重 ${merged} 条${maxCount > 0 ? `（上限 ${maxCount}）` : ''}`);
                            return okResult(merged, title, primary.hit.animeTitle, 1, agg);
                        }
                    }
                }
            }
            if (!lastFailReason) {
                lastFailReason = `已精确匹配 ${selected.length} 个平台条目，但都取不到有效弹幕（服务端这些条目的弹幕库为空）`;
            }
            log.info(`[danmuApi] 未命中（多元聚合 ${selected.length} 个平台均无有效弹幕）→ 降级内置B站 | title=${title} ep=${ep}`);
            return null;
        }
        for (const hit of hits.slice(0, MAX_TRIES)) {
            const e = hit.seasonTier === SEASON_TIER_UNMARKED_VERIFY
                ? await pickVerifiedEpisode(hit, ep, verifyTitle)
                : await pickEpisode(hit, ep);
            if (!e) {
                log.info(`[danmuApi] 条目无第 ${ep} 集，换下一个 | ${hit.animeTitle}`);
                continue;
            }
            const count = await fetchXml(e.episodeId, out);
            if (count > 0) {
                if (seriesKey)
                    rememberSeries(seriesKey, hit);
                log.info(`[danmuApi] ✅ 命中 | ${hit.animeTitle} · ${e.episodeTitle || ('第' + ep + '集')} | ${count} 条 (titleTier=${hit.titleTier} seasonTier=${hit.seasonTier} src=${hit.source})`);
                return okResult(count, title, hit.animeTitle, 1);
            }
        }
        if (!lastFailReason) {
            lastFailReason = `已精确匹配 ${Math.min(hits.length, MAX_TRIES)} 个条目，但都取不到有效弹幕（服务端这些条目的弹幕库为空）`;
        }
        log.info(`[danmuApi] 未命中（${Math.min(hits.length, MAX_TRIES)} 个精确匹配条目均无有效弹幕）→ 降级内置B站(模糊匹配) | title=${title} ep=${ep}`);
        return null;
    }
    catch (e) {
        lastFailReason = `自建源请求异常：${e?.message || e}`;
        log.warn(`[danmuApi] autoFetch 异常 → 降级内置B站: ${e?.message || e}`);
        return null;
    }
}
/**
 * 手动搜索路径：返回 Lua 期望形状的候选列表（bvid 位填 `dmapi:<episodeId>`）。
 * [lc-1220] 未标季条目也放行进候选（exactMatchTier 返回待核验档即可入列）：候选菜单里
 * 用户能看到「条目名 · 分集标题」，选不选、对不对由人眼把关——与 B站 候选同权。
 * 无候选返回 null（调用方降级到 B站 候选）。
 */
async function candidates(title, ep, season = 0) {
    if (!isActive())
        return null;
    try {
        const hits = await searchAnimes(title, season, extractEpisodeTitle(title));
        const out = [];
        for (const hit of hits.slice(0, MAX_TRIES + 2)) {
            // [lc-1220] 待核验条目标题核不上时不直接丢弃：回落 pickEpisode 按集号列出，
            // 候选菜单里有「条目名 · 分集标题」可看，选不选由用户把关（与 B站 候选同权）。
            let e = hit.seasonTier === SEASON_TIER_UNMARKED_VERIFY
                ? await pickVerifiedEpisode(hit, ep, extractEpisodeTitle(title))
                : await pickEpisode(hit, ep);
            if (!e && hit.seasonTier === SEASON_TIER_UNMARKED_VERIFY) {
                e = await pickEpisode(hit, ep);
            }
            if (!e)
                continue;
            // [lc-1270] UI 精简（对齐弹弹play 行的「干净主名 + 右侧短 hint」）：
            // 主名剥「(年份)【类型】from 平台」尾缀；平台单独走 platform 字段给 hint。
            const mainName = hit.animeTitle
                .replace(/\s*[\(（](?:19|20)\d{2}[\)）]\s*/g, '')
                .replace(/【[^】]*】/g, '')
                .replace(/\s*from\s+[a-z0-9]+\s*$/i, '')
                .trim();
            const plat = (hit.animeTitle.match(/from\s+([a-z0-9]+)/i) || [])[1] || '';
            out.push({
                index: out.length,
                cid: null,
                // [lc-1259] bvid 编码 animeId:episodeId（旧格式仅 episodeId）——用户选定后主进程
                //   直接拿到 animeId 播种系列记忆，无需反查（danmu_api 无按 episodeId 反查条目的端点）
                bvid: exports.ID_PREFIX + hit.animeId + ':' + e.episodeId,
                title: e.episodeTitle ? `${mainName} · ${e.episodeTitle}` : mainName,
                source: '自建源',
                season: season || 0,
                is_compilation: false,
                sim: 1,
                platform: plat,
            });
        }
        if (!out.length) {
            log.info(`[danmuApi] 候选未命中（无精确匹配条目）→ 降级内置B站候选 | title=${title} ep=${ep}`);
            return null;
        }
        log.info(`[danmuApi] ✅ 自建源候选 ${out.length} 个 | title=${title} ep=${ep}`);
        return out;
    }
    catch (e) {
        log.warn(`[danmuApi] candidates 异常 → 降级内置B站: ${e?.message || e}`);
        return null;
    }
}
/** [lc-1259] 由 animeId 拉条目详情构造 AnimeHit（手动选定播种记忆用）。 */
async function hitFromAnimeId(animeId) {
    try {
        const res = await getJsonFailover(`/api/v2/bangumi/${animeId}`, 12000);
        const j = res ? res.j : null;
        const b = j && j.bangumi;
        if (!b || !b.animeId)
            return null;
        return {
            animeId: Number(b.animeId),
            animeTitle: String(b.animeTitle || ''),
            episodeCount: Array.isArray(b.episodes) ? b.episodes.length : 0,
            source: String(b.source || ''),
            seasonTier: 0, // 用户手动选定 = 最高可信度，占最优档
        };
    }
    catch {
        return null;
    }
}
/** 用户在候选列表里选了自建源条目（伪 bvid = `dmapi:[<animeId>:]<episodeId>`）后按 id 拉弹幕。
 *  [lc-1259] 候选 id 携带 animeId（candidates 生成时已知），选定后直接用它播种系列记忆——
 *  这是最可靠的播种路径：用户手动选定即明确指认「就是这部」，后续集不必再依赖各集标题都能搜中。
 *  兼容旧格式（仅 episodeId，无 animeId）时不播种，行为同旧版。 */
async function fetchById(prefixedId, title, out, seriesKey = '') {
    const raw = String(prefixedId || '').replace(/^dmapi:/, '');
    const parts = raw.split(':');
    // 新格式 `animeId:episodeId`；旧格式 `episodeId`
    const animeId = parts.length >= 2 ? parseInt(parts[0], 10) : 0;
    const id = parts.length >= 2 ? parseInt(parts[1], 10) : parseInt(parts[0], 10);
    if (!id)
        return { ok: false, error: '自建源候选 id 无效' };
    if (!isActive())
        return { ok: false, error: '自建弹幕接口未启用' };
    const count = await fetchXml(id, out);
    if (count <= 0)
        return { ok: false, error: '自建弹幕接口未返回弹幕' };
    if (seriesKey && animeId) {
        try {
            const hit = await hitFromAnimeId(animeId);
            if (hit) {
                rememberSeries(seriesKey, hit);
                log.info(`[danmuApi] ✅ 手动选定已播种系列记忆 | ${hit.animeTitle} (animeId=${animeId} series=${seriesKey.slice(0, 8)}…)`);
            }
        }
        catch (e) {
            log.warn('[danmuApi] 播种系列记忆失败（不影响本次弹幕）:', e.message);
        }
    }
    log.info(`[danmuApi] ✅ 按选定 id 拉取成功 | episodeId=${id} | ${count} 条`);
    return okResult(count, title, title, null);
}
/** 手动「一键聚合全部自建源」：按逗号分隔的 `[<animeId>:]<episodeId>` 列表并发拉取并去重合并。 */
async function fetchByIds(rawList, title, out, seriesKey = '') {
    if (!isActive())
        return { ok: false, error: '自建弹幕接口未启用' };
    const tokens = String(rawList || '').split(',').map((s) => s.trim()).filter(Boolean);
    const items = [];
    const seenEp = new Set();
    for (const tok of tokens) {
        const parts = tok.split(':');
        const animeId = parts.length >= 2 ? parseInt(parts[0], 10) : 0;
        const epId = parts.length >= 2 ? parseInt(parts[1], 10) : parseInt(parts[0], 10);
        if (!epId || seenEp.has(epId))
            continue;
        seenEp.add(epId);
        items.push({ animeId, epId });
        if (items.length >= MULTI_AGGREGATE_MAX_PLATFORMS)
            break;
    }
    if (!items.length)
        return { ok: false, error: '一键聚合候选 id 列表为空' };
    const fetched = await Promise.all(items.map(async (it) => {
        const xmlRes = await fetchXmlText(it.epId);
        return { ...it, xmlRes };
    }));
    const usable = fetched.filter((x) => x.xmlRes && x.xmlRes.count > 0);
    if (!usable.length)
        return { ok: false, error: '所选自建源条目均未返回有效弹幕' };
    let count = 0;
    if (usable.length === 1) {
        count = writeRawXml(out, usable[0].xmlRes.body) ? usable[0].xmlRes.count : 0;
    }
    else {
        count = writeMergedXml(out, usable.map((u) => u.xmlRes.body));
    }
    if (count <= 0)
        return { ok: false, error: '自建源聚合 XML 写入失败' };
    if (seriesKey && usable[0].animeId) {
        try {
            const hit = await hitFromAnimeId(usable[0].animeId);
            if (hit)
                rememberSeries(seriesKey, hit);
        }
        catch (_) { /* 记忆失败不影响本次弹幕 */ }
    }
    const agg = usable.map((u) => `#${u.epId}(${u.xmlRes.count})`).join('+');
    log.info(`[danmuApi] ✅ 一键聚合 ${usable.length}/${items.length} 个自建源条目 | ${agg} → 去重 ${count} 条`);
    return okResult(count, title, `${title}（自建源 ${usable.length} 源聚合）`, null, agg);
}
/** 设置面板「测试连接」：探一次搜索接口，回可读结论。 */
async function testConnection(baseOverride) {
    const raw = String(baseOverride || '').trim() || fnConfig.getDanmuApiBase();
    const base = String(raw || '').trim().replace(/\/+$/, '');
    if (!base)
        return { ok: false, message: '请先填写服务地址' };
    if (!isValidBase(base))
        return { ok: false, message: '地址格式应为 http://IP:端口（如 http://192.168.1.10:9321）' };
    const j = await getJson(`${base}/api/v2/search/anime?keyword=${encodeURIComponent('测试')}`, 8000);
    if (!j)
        return { ok: false, message: '连不上（地址/端口/防火墙/Docker 未运行？）' };
    if (j.success === false)
        return { ok: false, message: '服务有响应但报错：' + String(j.errorMessage || '未知') };
    const n = Array.isArray(j.animes) ? j.animes.length : 0;
    return { ok: true, message: `连通正常（试搜「测试」返回 ${n} 条结果）` };
}
const DIAG_DEF = { timeoutMs: 8000, repeats: 3, keyword: '测试', deep: true, tryProxy: true };
/** 网络层错误码 → 人话。这张表就是「连不上」的归因字典。 */
const NET_ERR_HINT = {
    ECONNREFUSED: '对端明确拒绝：该端口上没有在监听的服务（容器没起 / 端口没映射 / 防火墙 REJECT）。',
    ECONNRESET: '连上就被掐断：端口上跑的可能是别的服务，或反代不认这个 Host/IP。',
    ETIMEDOUT: '包被静默丢弃（没人应答）：公网端口未开放 / 云安全组 / 防火墙 DROP / 路由不可达。',
    EHOSTUNREACH: '本机没有到该地址的路由：多半是不在同一网段且没有可达网关。',
    ENETUNREACH: '本机对应网络接口未启用：断网 / VPN 或 Tailscale 未连接。',
    ENOENT: '本机网络栈拒绝该地址（常见于目标为保留地址）。',
    EACCES: '地址被系统拒绝：试图连接本机保留端口。',
    ENOTFOUND: '域名解析不到：域名写错 / 未托管 / DDNS 记录没更新。',
    EAI_AGAIN: 'DNS 临时失败：本机 DNS 服务器无响应或抖动 —— 这类失败天然是间歇性的。',
    EAI_FAIL: 'DNS 查询被服务器拒绝。',
    ERR_TLS_INVALID_CONTEXT: 'TLS 上下文非法：IP 字面量做 SNI 不被允许。',
};
/** TLS 层错误码 → 人话（自签/域名不符是公网 https 的头号死因，必须单独归因）。 */
const TLS_ERR_HINT = {
    DEPTH_ZERO_SELF_SIGNED_CERT: '自签证书（证书不是任何 CA 签发的）。',
    SELF_SIGNED_CERT_IN_CHAIN: '证书链里含自签证书（常见于 NAS/反代用 openssl 自签）。',
    UNABLE_TO_VERIFY_LEAF_SIGNATURE: '证书链不完整，无法验证到根 CA。',
    UNKNOWN_CA: '签发 CA 不被本机信任。',
    UNABLE_TO_GET_ISSUER_CERT: '拿不到签发者证书：服务端没把中间证书一起发出来。',
    CERT_HAS_EXPIRED: '证书已过期。',
    HOSTNAME_VERIFY_ERROR: '证书里的名字与所连地址不符。',
    ERR_TLS_CERT_ALTNAME_INVALID: '证书的 SAN 不覆盖所连的域名/IP。',
    CIRCLE_DEBUG: '证书链成环（服务端配置错误）。',
};
const errHintOf = (code) => {
    return NET_ERR_HINT[code] || TLS_ERR_HINT[code] || '';
};
/**
 * [lc-1104 同源约束] 诊断结果会被用户整段截图转贴，所以这里把 base 压成「协议 + host:port + 有没有路径前缀」。
 * danmu_api 的 TOKEN 就是 base 的路径段，任何原样回显等于把凭据公开。
 */
function maskBase(base) {
    try {
        const p = new URL(base);
        const prefix = String(p.pathname || '').replace(/\/+$/, '');
        return `${p.protocol}//${p.host}${prefix ? '/<路径前缀·已隐藏>' : ''}`;
    }
    catch (_) {
        return '(无法解析的地址)';
    }
}
function ipFamilyOf(h) {
    if (/^\d{1,3}(\.\d{1,3}){3}$/.test(h))
        return 4;
    if (h.includes(':'))
        return 6;
    return 0;
}
function ipv4ToLong(s) {
    const p = s.split('.').map((n) => parseInt(n, 10));
    if (p.length !== 4 || p.some((n) => !(n >= 0 && n <= 255)))
        return -1;
    return ((p[0] * 256 + p[1]) * 256 + p[2]) * 256 + p[3];
}
/** 地址属于哪一类 —— 直接决定「公网连不上」是不是「填了个只在局域网有效的地址」。 */
function classifyHost(h) {
    const fam = ipFamilyOf(h);
    let host = h;
    if (fam === 6) {
        const br = host.indexOf(']');
        if (br > 0)
            host = host.slice(1, br);
        const lo = host === '::1' || /^f[cd]/i.test(host);
        return { kind: lo ? '回环(IPv6)' : 'IPv6 地址', ip: host, v6: true };
    }
    if (fam !== 4)
        return { kind: '域名', ip: '', v6: false };
    const a = parseInt(host.split('.')[0], 10);
    const b = parseInt(host.split('.')[1], 10);
    if (a === 127)
        return { kind: '回环(仅本机)', ip: host, v6: false };
    if (a === 169 && b === 254)
        return { kind: '链路本地(169.254/16)', ip: host, v6: false };
    if (a === 10 || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168)) {
        return { kind: '私网(局域网)', ip: host, v6: false };
    }
    if (a === 100 && b >= 64 && b <= 127)
        return { kind: 'CGNAT/隧道段(100.64/10)', ip: host, v6: false };
    if (a === 0)
        return { kind: '保留地址', ip: host, v6: false };
    return { kind: '公网 IP', ip: host, v6: false };
}
/** 本机是否有网口与目标在同一子段（Tailscale/CGNAT 段同理）—— 没有就说明此刻这个地址根本不可达。 */
function localRouteCovers(ip) {
    const target = ipv4ToLong(ip);
    const nets = [];
    if (target < 0)
        return { covered: false, same: '', nets };
    let covered = false;
    let same = '';
    const ifaces = os.networkInterfaces();
    for (const name of Object.keys(ifaces)) {
        for (const a of ifaces[name] || []) {
            if (a.family !== 'IPv4')
                continue;
            const net4 = a.netmask ? ipv4ToLong(a.netmask) : -1;
            if (net4 <= 0)
                continue;
            const self = ipv4ToLong(a.address);
            const network = self & net4;
            const bits = (() => { let n = 0; let m = net4 >>> 0; while (m) {
                m = (m << 1) >>> 0;
                n++;
            } return n; })();
            nets.push(`${name} ${a.address}/${bits}`);
            if (((target & net4) >>> 0) === (network >>> 0)) {
                covered = true;
                same = `${name} ${a.address}/${bits}`;
            }
        }
    }
    return { covered, same, nets };
}
function tcpProbe(host, port, timeoutMs, family) {
    return new Promise((resolve) => {
        const t0 = Date.now();
        let done = false;
        let sock;
        const finish = (ok, err, remote, via) => {
            if (done)
                return;
            done = true;
            try {
                sock?.destroy();
            }
            catch (_) { /* ignore */ }
            resolve({ ok, ms: Date.now() - t0, err: err || '', remote: remote || '', via: via || '' });
        };
        const opt = { host, port };
        if (family)
            opt.family = family;
        try {
            sock = net.connect(opt);
        }
        catch (e) {
            finish(false, String(e?.code || e?.message || 'CONNECT_THROW'));
            return;
        }
        sock.setTimeout(timeoutMs);
        sock.on('connect', () => finish(true, '', `${sock.remoteAddress}:${sock.remotePort}`, String(sock.localAddress)));
        sock.on('timeout', () => finish(false, 'ETIMEDOUT'));
        sock.on('error', (e) => finish(false, String(e?.code || e?.message || 'SOCK_ERROR')));
    });
}
function tlsProbe(host, port, timeoutMs, reject) {
    return new Promise((resolve) => {
        const t0 = Date.now();
        let done = false;
        let sock;
        const finish = (ok, extra, err) => {
            if (done)
                return;
            done = true;
            try {
                sock?.destroy();
            }
            catch (_) { /* ignore */ }
            resolve({
                ok, ms: Date.now() - t0, err: err || '',
                proto: (extra && extra.proto) || '', to: (extra && extra.to) || '', cn: (extra && extra.cn) || '',
            });
        };
        const isIp = ipFamilyOf(host) !== 0;
        const opt = {
            host, port, rejectUnauthorized: reject, timeout: timeoutMs,
            // IP 字面量不能做 SNI（Node 会直接拒），域名才带 servername
            ...(isIp ? {} : { servername: host }),
        };
        try {
            sock = tls.connect(opt);
        }
        catch (e) {
            finish(false, undefined, String(e?.code || e?.message || 'TLS_THROW'));
            return;
        }
        sock.setTimeout(timeoutMs);
        sock.on('secureConnect', () => {
            let to = '';
            let cn = '';
            try {
                const c = sock.getPeerCertificate();
                to = String((c && c.valid_to) || '');
                cn = String((c && c.subject && c.subject.CN) || '');
            }
            catch (_) { /* ignore */ }
            finish(true, { proto: `${sock.getProtocol() || ''}`, to, cn });
        });
        sock.on('timeout', () => finish(false, undefined, 'ETIMEDOUT'));
        sock.on('error', (e) => finish(false, undefined, String(e?.code || e?.message || 'TLS_ERROR')));
    });
}
async function dnsProbe(host, timeoutMs) {
    const t0 = Date.now();
    const servers = (() => { try {
        return dns.getServers().join(' ');
    }
    catch (_) {
        return '(未知)';
    } })();
    try {
        const rows = await Promise.race([
            dns.promises.lookup(host, { all: true, verbatim: true }),
            new Promise((_res, rej) => setTimeout(() => rej(Object.assign(new Error('DNS_TIMEOUT'), { code: 'ETIMEDOUT' })), timeoutMs)),
        ]);
        const list = Array.isArray(rows) ? rows : [rows];
        return {
            err: '',
            v4: list.filter((r) => r.family === 4).map((r) => r.address),
            v6: list.filter((r) => r.family === 6).map((r) => r.address),
            servers, ms: Date.now() - t0,
        };
    }
    catch (e) {
        return { err: String(e?.code || e?.message || 'DNS_ERROR'), v4: [], v6: [], servers, ms: Date.now() - t0 };
    }
}
const countXml = (s) => (String(s || '').match(/<d\s+p=/g) || []).length;
/**
 * 跑一套分层诊断。onStep 每完成一项回调一次（公网下一套可能要几十秒，必须让用户看着它长出来）。
 * 本函数不抛异常：任何一项出错都落成一条 fail/warn 记录。
 */
async function diagnose(baseOverride, cfg = {}, onStep) {
    const conf = { ...DIAG_DEF, ...cfg };
    const timeoutMs = Math.min(60000, Math.max(1000, Number(conf.timeoutMs) || DIAG_DEF.timeoutMs));
    const repeats = Math.min(20, Math.max(1, Math.round(Number(conf.repeats) || DIAG_DEF.repeats)));
    const keyword = (String(conf.keyword || '').trim() || DIAG_DEF.keyword).slice(0, 40);
    const steps = [];
    const push = (s) => {
        steps.push(s);
        try {
            if (onStep)
                onStep(s);
        }
        catch (_) { /* ignore */ }
        log.info(`[danmuApi诊断] ${s.state.toUpperCase().padEnd(4)} ${s.label} (${s.ms}ms) | ${s.detail}${s.hint ? ' | 建议: ' + s.hint : ''}`);
        // 明细走 info 而非 debug：生产默认级别是 INFO，log.debug 根本不会落进 app.log，而这条正是排查要看的。
        if (s.dbg)
            log.info(`[danmuApi诊断·明细] ${s.label} | ${s.dbg}`);
        return s;
    };
    const raw = String(baseOverride || fnConfig.getDanmuApiBase() || '').trim().replace(/\/+$/, '');
    // ── ① 地址形态 ──
    if (!raw) {
        push({ id: 'base', label: '地址形态', state: 'fail', ms: 0, detail: '地址为空（面板没填，也没保存过）', hint: '填入 http://IP:端口 后再诊断' });
        return { steps, summary: '地址为空，无法诊断', maskedBase: '(空)' };
    }
    let url = null;
    try {
        url = new URL(raw);
    }
    catch (_) { /* 下面按非法处理 */ }
    if (!url || !/^https?:$/.test(url.protocol) || !url.hostname) {
        push({ id: 'base', label: '地址形态', state: 'fail', ms: 0, detail: `无法解析：${raw.slice(0, 40)}`, hint: '要带协议头，如 http://192.168.1.10:9321' });
        return { steps, summary: '地址格式非法', maskedBase: '(无法解析)' };
    }
    const port = Number(url.port) || (url.protocol === 'https:' ? 443 : 80);
    const hc = classifyHost(url.hostname);
    const prefixLen = String(url.pathname || '').replace(/\/+$/, '').length;
    const baseOk = isValidBase(raw);
    push({
        id: 'base', label: '地址形态', state: baseOk ? 'ok' : 'fail', ms: 0,
        detail: `${maskBase(raw)} ｜ ${url.protocol.replace(':', '').toUpperCase()} 端口 ${port} ｜ 主机类型: ${hc.kind}`
            + `${prefixLen ? ' ｜ 带路径前缀(长度 ' + prefixLen + '，内容已隐藏)' : ' ｜ 无路径前缀'}`,
        hint: baseOk ? undefined
            : '当前只接受 http(s)://主机[:端口][/前缀]（主机名不含下划线、不支持 IPv6 字面量方括号写法）',
    });
    if (!baseOk)
        return { steps, summary: '地址格式非法，后续项未测', maskedBase: maskBase(raw) };
    // ── ② 本机路由：这个地址在我此刻的网络里到底存不存在 ──
    let routeNote = '';
    if (hc.v6) {
        push({ id: 'route', label: '本机路由', state: 'skip', ms: 0, detail: '目标是 IPv6 地址，跳过子网比对' });
    }
    else if (hc.kind === '域名') {
        push({ id: 'route', label: '本机路由', state: 'skip', ms: 0, detail: '目标是域名，先看下面「域名解析」拿到的 IP' });
    }
    else {
        const r = localRouteCovers(hc.ip);
        const lanish = hc.kind === '私网(局域网)' || hc.kind === 'CGNAT/隧道段(100.64/10)' || hc.kind === '链路本地(169.254/16)';
        if (r.covered) {
            push({ id: 'route', label: '本机路由', state: 'ok', ms: 0, detail: `目标与本机网口同网段：${r.same}` });
        }
        else {
            // 覆盖不到**不判失败**：实测 Tailscale/VPN 这类 /32 策略路由与目标不同网段也照样能通
            // （本机无 100.64/10 网口，192.168.1.10 却 6ms 建连成功）。可达性只由下面的 TCP 实测下结论。
            routeNote = lanish ? '；且本机没有能直达它的网口 —— 你多半已不在这个网络里（公网/换网/VPN 未连）' : '';
            push({
                id: 'route', label: '本机路由', state: 'skip', ms: 0,
                detail: `本机网口里没有与 ${hc.ip} 同网段的（现有：${r.nets.join('、') || '(无 IPv4 网口)'}）；/32 策略路由与隧道也能通，以 TCP 实测为准`,
            });
        }
    }
    // ── ③ DNS（域名才测） ──
    let addrs = [];
    if (hc.kind === '域名') {
        const d = await dnsProbe(url.hostname, Math.min(timeoutMs, 8000));
        addrs = [...d.v4, ...d.v6];
        const only6 = d.v4.length === 0 && d.v6.length > 0;
        push({
            id: 'dns', label: '域名解析', state: d.err ? 'fail' : only6 ? 'warn' : 'ok', ms: d.ms,
            detail: d.err ? `解析失败 ${d.err}（本机 DNS: ${d.servers}）`
                : `IPv4: ${d.v4.join(', ') || '无'} ｜ IPv6: ${d.v6.join(', ') || '无'} ｜ 本机 DNS: ${d.servers}`,
            dbg: `dns.promises.lookup(${url.hostname}, verbatim) → `
                + (d.err ? `err=${d.err}` : `v4=[${d.v4.join(',') || '-'}] v6=[${d.v6.join(',') || '-'}]`)
                + ` ｜ ${d.ms}ms ｜ 系统 DNS: ${d.servers}`,
            hint: d.err ? errHintOf(d.err)
                : only6 ? '只解析到 IPv6：若本机或出口链路 IPv6 不通，连接就会间歇性失败 —— 建议给域名补 A 记录，或强制走 IPv4' : undefined,
        });
        if (d.err)
            return { steps, summary: `DNS 未通过：${d.err}`, maskedBase: maskBase(raw) };
    }
    else {
        push({ id: 'dns', label: '域名解析', state: 'skip', ms: 0, detail: `目标是 ${hc.kind}，无需解析` });
        addrs = [hc.ip];
    }
    // ── ④ TCP 建连 ──
    const tcp = await tcpProbe(url.hostname, port, Math.min(timeoutMs, 6000), hc.v6 ? 6 : undefined);
    let perIp = '';
    if (!tcp.ok && addrs.length > 1) {
        // 域名解析到多个地址（DDNS 改过但旧 A 记录没删就会这样）：逐个探，才能看出是哪个地址是死的
        const parts = [];
        for (const a of addrs) {
            const one = await tcpProbe(a, port, 3000, ipFamilyOf(a) === 6 ? 6 : 4);
            parts.push(`${a} ${one.ok ? '通' : '不通(' + one.err + ')'}`);
        }
        perIp = ` ｜ 逐地址: ${parts.join('、')}`;
    }
    push({
        id: 'tcp', label: 'TCP 建连', state: tcp.ok ? 'ok' : 'fail', ms: tcp.ms,
        detail: (tcp.ok ? `可建连 → ${tcp.remote}（本机出口 ${tcp.via}）` : `失败 ${tcp.err}`) + perIp,
        hint: tcp.ok ? undefined : (errHintOf(tcp.err) || '') + (routeNote ? routeNote : ''),
        dbg: `net.connect(${url.hostname}:${port}${hc.v6 ? ' IPv6' : ''}) → ${tcp.ok ? 'connected' : 'FAILED'}`
            + ` ｜ 远端 ${tcp.remote || '-'} ｜ 本机出口 ${tcp.via || '-'} ｜ ${tcp.ms}ms`
            + `${tcp.err ? ' ｜ err=' + tcp.err : ''}${perIp}`,
    });
    if (!tcp.ok)
        return { steps, summary: `TCP 不通：${tcp.err}`, maskedBase: maskBase(raw) };
    // ── ⑤ TLS 握手（仅 https） ──
    if (url.protocol === 'https:') {
        const strict = await tlsProbe(url.hostname, port, Math.min(timeoutMs, 8000), true);
        if (strict.ok) {
            push({
                id: 'tls', label: 'TLS 证书', state: 'ok', ms: strict.ms,
                detail: `握手成功 ${strict.proto}｜证书 CN=${strict.cn || '(无)'} 到期 ${strict.to || '(未知)'}`,
                dbg: `严格校验 通过 ｜ ${strict.proto} ｜ CN=${strict.cn || '(无)'} ｜ 到期=${strict.to || '(未知)'} ｜ ${strict.ms}ms`,
            });
        }
        else {
            const loose = await tlsProbe(url.hostname, port, Math.min(timeoutMs, 8000), false);
            push({
                id: 'tls', label: 'TLS 证书', state: 'fail', ms: strict.ms,
                detail: `证书校验被拒 ${strict.err}` + (loose.ok ? `；关掉校验后握手能成功（${loose.proto || 'TLS'}，到期 ${loose.to || '未知'}）` : ''),
                hint: loose.ok
                    ? `${errHintOf(strict.err)} 服务端证书不受本机信任：本应用按标准校验证书，所以会一直连不上（浏览器可能因为你手动信任过而能打开）。要么换成 http，要么给服务配一份受信任证书。`
                    : `${errHintOf(strict.err)} 且关闭校验也握不上，多半是端口上不是 TLS 服务。`,
                dbg: `严格校验 失败 err=${strict.err}（${strict.ms}ms）`
                    + ` ｜ 免校验=${loose.ok ? '通' : '失败 err=' + (loose.err || '未知')}（${loose.ms}ms）`
                    + `${loose.ok ? ` ｜ ${loose.proto} CN=${loose.cn || '(无)'} 到期=${loose.to || '(未知)'}` : ''}`,
            });
            return { steps, summary: `TLS 未通过：${strict.err}`, maskedBase: maskBase(raw) };
        }
    }
    else {
        push({ id: 'tls', label: 'TLS 证书', state: 'skip', ms: 0, detail: '地址是 http，无 TLS 环节（公网传输请自行评估泄露风险）' });
    }
    // ── ⑥ 服务应答：GET 配置的根 ──
    const root = await httpGetEx(`${url.protocol}//${url.host}${String(url.pathname || '/').replace(/\/+$/, '')}/`, Math.min(timeoutMs, 8000));
    push({
        id: 'root', label: '服务应答', state: root.err && !root.status ? 'fail' : root.status ? 'ok' : 'warn', ms: root.ms,
        detail: root.err && !root.status ? `请求失败 ${root.err}`
            : `HTTP ${root.status || '(无响应)'} ${(root.bytes / 1024).toFixed(1)}KB${root.server ? ' ｜ Server: ' + root.server : ''}${root.ctype ? ' ｜ ' + root.ctype : ''}`,
        hint: root.err ? errHintOf(root.err)
            : root.status >= 400 ? `根路径返回 ${root.status}：如果配了反向代理，可能是代理没转发到容器；直连端口则多半正常（本服务根路径不一定提供页面）` : undefined,
        dbg: root.dbg,
    });
    // ── ⑦ 三跳业务链路 ──
    const searchUrl = `${raw}/api/v2/search/anime?keyword=${encodeURIComponent(keyword)}`;
    const s1 = await httpGetEx(searchUrl, timeoutMs);
    let sj = null;
    let searchState = 'fail';
    let sDetail = '';
    let sHint;
    let animeId = 0;
    if (s1.err && !s1.status) {
        sDetail = `请求失败 ${s1.err}（超时上限 ${timeoutMs}ms）`;
        sHint = errHintOf(s1.err) || (s1.err === 'ETIMEDOUT' ? `本跳耗时已超 ${timeoutMs}ms：把上面的「超时」调大再试（服务端首次搜某个词要回源多平台，实测可到 3s 以上）` : undefined);
    }
    else if (s1.status < 200 || s1.status >= 300) {
        sDetail = `HTTP ${s1.status}${s1.errMsg ? `（服务自报：${s1.errMsg}）` : ''}${s1.server ? '，Server: ' + s1.server : ''}`;
        sHint = s1.status === 404 ? '接口路径 404：地址里的路径前缀或反代改写规则不对（danmu_api 的接口固定在 /api/v2/…）'
            : s1.status === 401 || s1.status === 403
                ? `HTTP ${s1.status}：地址末段的访问令牌前缀被服务端拒绝。实测同一服务「去掉末段令牌、直接用 http://IP:端口」就能正常查询 —— 请先删掉末段再测；确实开了令牌校验的话则改成正确的令牌`
                : '端口上可能是别的服务（不是 danmu_api），或被反代/防火墙拦在应用之外';
    }
    else {
        try {
            sj = JSON.parse(s1.body || '');
        }
        catch (_) { /* 非 JSON */ }
        if (!sj) {
            sDetail = `响应不是 JSON（${(s1.bytes / 1024).toFixed(1)}KB，${s1.ctype || '无 content-type'}）`;
            sHint = '多半是反代/登录页/验证码HTML，不是 danmu_api 的接口';
        }
        else if (sj.success === false) {
            sDetail = `服务自报失败：${String(sj.errorMessage || '未知').slice(0, 80)}`;
            sHint = '服务活着但这次查询失败，多为上游平台或数据库侧问题';
        }
        else {
            const n = Array.isArray(sj.animes) ? sj.animes.length : 0;
            searchState = n ? 'ok' : 'warn';
            const first = n ? sj.animes.find((a) => Number(a && a.animeId) > 0) : null;
            animeId = first ? Number(first.animeId) : 0;
            sDetail = `试搜「${keyword}」返回 ${n} 条` + (first ? `（首条 animeId=${animeId}，标题已省略）` : '');
            sHint = n ? undefined : '连通但 0 条：服务端没有这部片子，或它查上游时超时了。这类情况弹幕会自动降级到内置 B站 链路（不是连不上）';
        }
    }
    push({ id: 'search', label: '搜索接口 /api/v2/search/anime', state: searchState, ms: s1.ms, detail: sDetail, hint: sHint, dbg: s1.dbg });
    let episodeId = 0;
    if (conf.deep) {
        if (!animeId) {
            push({ id: 'bangumi', label: '分集接口 /api/v2/bangumi', state: 'skip', ms: 0, detail: '上一跳没拿到 animeId' });
            push({ id: 'comment', label: '弹幕接口 /api/v2/comment', state: 'skip', ms: 0, detail: '上一跳没拿到 episodeId' });
        }
        else {
            const b = await httpGetEx(`${raw}/api/v2/bangumi/${animeId}`, Math.min(Math.max(timeoutMs, 12000), 30000));
            const bj = b.body ? (() => { try {
                return JSON.parse(b.body);
            }
            catch (_) {
                return null;
            } })() : null;
            const eps = bj && bj.bangumi && Array.isArray(bj.bangumi.episodes) ? bj.bangumi.episodes : [];
            episodeId = eps.length ? Number(eps[0].episodeId) || 0 : 0;
            push({
                id: 'bangumi', label: '分集接口 /api/v2/bangumi',
                state: eps.length ? 'ok' : 'fail', ms: b.ms,
                detail: b.err && !b.status ? `请求失败 ${b.err}`
                    : eps.length ? `条目存在，分集 ${eps.length} 个（首集 episodeId=${episodeId}）`
                        : `条目里 0 个分集（HTTP ${b.status || '-'}）`,
                hint: eps.length ? undefined : '搜索有结果但条目拿不到分集：服务端该条数据不完整，实际播放时会降级内置 B站',
                dbg: b.dbg,
            });
            if (!episodeId) {
                push({ id: 'comment', label: '弹幕接口 /api/v2/comment', state: 'skip', ms: 0, detail: '上一跳没拿到 episodeId' });
            }
            else {
                const c = await httpGetEx(`${raw}/api/v2/comment/${episodeId}?format=xml`, Math.min(Math.max(timeoutMs, 30000), 45000));
                const n = countXml(c.body || '');
                push({
                    id: 'comment', label: '弹幕接口 /api/v2/comment', state: n ? 'ok' : 'warn', ms: c.ms,
                    detail: c.err && !c.status ? `请求失败 ${c.err}` : `XML ${(c.bytes / 1024).toFixed(1)}KB，解析出 ${n} 条弹幕`,
                    hint: n ? undefined : '接口通但这一集没有弹幕（或返回 0 条）：属服务端数据问题，播放时会降级内置 B站',
                    dbg: c.dbg + ` ｜ 响应预览: ${JSON.stringify(String(c.body || '').slice(0, 60))}`,
                });
            }
        }
    }
    else {
        push({ id: 'bangumi', label: '分集接口 /api/v2/bangumi', state: 'skip', ms: 0, detail: '未勾选端到端三跳' });
        push({ id: 'comment', label: '弹幕接口 /api/v2/comment', state: 'skip', ms: 0, detail: '未勾选端到端三跳' });
    }
    // ── ⑧ 重复探测：把「有时连得上有时连不上」量出来 ──
    const runs = [];
    for (let i = 0; i < repeats; i++) {
        const p = await httpGetEx(searchUrl, timeoutMs);
        const ok = !!p.status && p.status >= 200 && p.status < 300 && !p.err;
        runs.push({ ok, ms: p.ms });
        push({
            id: `repeat${i + 1}`, label: `重复探测 ${i + 1}/${repeats}`, state: ok ? 'ok' : 'fail', ms: p.ms,
            detail: ok ? `HTTP ${p.status} ${(p.bytes / 1024).toFixed(1)}KB` : (p.err || `HTTP ${p.status}`),
            dbg: p.dbg,
        });
    }
    const okRuns = runs.filter((r) => r.ok);
    const sorted = okRuns.map((r) => r.ms).sort((a, b) => a - b);
    const med = sorted.length ? sorted[Math.floor(sorted.length / 2)] : 0;
    const slowest = sorted.length ? sorted[sorted.length - 1] : 0;
    const flaky = runs.length - okRuns.length;
    push({
        id: 'jitter', label: '耗时与稳定性', state: flaky ? 'fail' : slowest > timeoutMs * 0.6 ? 'warn' : 'ok', ms: med,
        detail: `${okRuns.length}/${runs.length} 次成功 ｜ 最快 ${sorted[0] || 0}ms ｜ 中位 ${med}ms ｜ 最慢 ${slowest}ms ｜ 当前超时 ${timeoutMs}ms`,
        dbg: `逐次 ${runs.map((r) => `${r.ms}ms${r.ok ? '' : '(失败)'}`).join(' ')} ｜ 成功 ${okRuns.length}/${runs.length} ｜ 极差 ${slowest - (sorted[0] || 0)}ms`,
        hint: flaky
            ? `同一地址同一接口 ${flaky} 次失败 —— 「时好时坏」被复现。服务端首次搜某个词要回源多个平台（实测可达 3s 以上），之后命中缓存只要十几毫秒；如果失败的全是超时，把超时调大即可`
            : slowest > timeoutMs * 0.6 ? `最慢一次已到 ${slowest}ms，超过当前超时上限的六成 —— 公网/高延迟网络下建议把超时调到 ${Math.max(timeoutMs, Math.round(slowest * 2.5 / 500) * 500)}ms 以上，否则会随机判为连不上` : undefined,
    });
    // ── ⑨ 代理旁路：本应用的弹幕请求只走直连，这条用来验「换代理是不是就通」 ──
    if (conf.tryProxy) {
        let agent = null;
        try {
            agent = (0, proxyAgent_1.resolveProxyAgent)();
        }
        catch (_) {
            agent = null;
        }
        if (!agent) {
            push({ id: 'proxy', label: '代理旁路', state: 'skip', ms: 0, detail: '未启用代理（环境变量 HTTPS_PROXY 与设置面板「自定义代理」都为空）' });
        }
        else {
            const p = await httpGetEx(searchUrl, timeoutMs, agent);
            const ok = !!p.status && p.status >= 200 && p.status < 300 && !p.err;
            push({
                id: 'proxy', label: '代理旁路', state: ok ? 'ok' : 'fail', ms: p.ms,
                detail: ok ? `走代理 HTTP ${p.status} ${(p.bytes / 1024).toFixed(1)}KB` : `走代理仍失败：${p.err || 'HTTP ' + p.status}`,
                dbg: p.dbg,
                hint: '注意：弹幕请求本身不经过这个代理（本模块只直连）。这里只是验证「挂上代理能不能通」——如果走代理通、直连不通，说明问题在你到 NAS 的那条网络路径上。',
            });
        }
    }
    else {
        push({ id: 'proxy', label: '代理旁路', state: 'skip', ms: 0, detail: '未勾选代理旁路' });
    }
    // ── 结论 ──
    const firstFail = steps.find((s) => s.state === 'fail');
    const warns = steps.filter((s) => s.state === 'warn');
    const summary = firstFail
        ? `卡在「${firstFail.label}」：${firstFail.detail}`
        : warns.length ? `链路可用，${warns.length} 项需注意：${warns.map((w) => w.label).join('、')}` : '全链路正常';
    return { steps, summary, maskedBase: maskBase(raw) };
}
/** 从 Lua 回流的可疑伪 bvid 里取出自建源 episodeId；不是自建源 id 返回 null。 */
function parsePrefixedId(bvid) {
    const s = String(bvid || '');
    return s.startsWith(exports.ID_PREFIX) ? s.slice(exports.ID_PREFIX.length) : null;
}
/** 从 `dmapi-all:...` 伪 bvid 里取出逗号分隔的自建源 id 列表。 */
function parsePrefixedAllIds(bvid) {
    const s = String(bvid || '');
    return s.startsWith(exports.ID_PREFIX_ALL) ? s.slice(exports.ID_PREFIX_ALL.length) : null;
}
