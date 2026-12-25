//! 直链解析、隐藏/可见 WebView 嗅探与反爬验证流程、以及 webrs 播放命令。

use super::rules::*;
use super::search::*;
use crate::webrs_webview::{
    ensure_persistent, eval_json, main_window_browser_args, park_webview, CAPTCHA_LABEL,
    SNIFFER_LABEL, WEBVIEW_UA,
};
use serde_json::{json, Value};
use std::sync::atomic::{AtomicU8, Ordering};
use scraper::Html;
use std::sync::{Arc, OnceLock};
use tauri::{AppHandle, Emitter, Manager, State};
use url::Url;

// ───────────────────────── 直链解析 ─────────────────────────

pub(super) static RE_MEDIA: OnceLock<regex::Regex> = OnceLock::new();
pub(super) static RE_REL: OnceLock<regex::Regex> = OnceLock::new();

pub(super) fn media_regex() -> &'static regex::Regex {
    RE_MEDIA.get_or_init(|| {
        regex::Regex::new(r#"https?://[^\s"'<>\\]+?\.(?:m3u8|mp4|flv)(?:\?[^\s"'<>\\]*)?"#).unwrap()
    })
}

pub(super) fn rel_regex() -> &'static regex::Regex {
    RE_REL.get_or_init(|| {
        regex::Regex::new(r#"["'](/[^\s"'<>\\]{4,200}?\.m3u8(?:\?[^\s"'<>\\]{0,200})?)["']"#).unwrap()
    })
}

/// 页面源码正则抽直链（多数站的播放器配置明文写在 JS 里）。m3u8 优先，其次 mp4/flv。
/// [lc-1752] 判断 URL 本身是否媒体直链（path 以 .m3u8/.mp4/.flv 结尾，忽略 query）。
/// delimited 采集源与部分直播源的选集地址直接就是可播直链，resolve 阶段免抓免嗅探。
pub(super) fn is_media_direct_url(url: &str) -> bool {
    let path = match url.split_once('?') {
        Some((p, _)) => p,
        None => url,
    };
    let path = path.split('#').next().unwrap_or(path);
    let lower = path.to_lowercase();
    [".m3u8", ".mp4", ".flv"].iter().any(|ext| lower.ends_with(ext))
}

pub(super) fn extract_from_html(html: &str, page_url: &str) -> Option<String> {
    // 常见转义（\/ → /）先还原
    let unescaped = html.replace("\\/", "/");
    let mut m3u8: Option<String> = None;
    let mut other: Option<String> = None;
    for m in media_regex().find_iter(&unescaped) {
        let u = m.as_str().to_string();
        if u.contains(".m3u8") && m3u8.is_none() {
            m3u8 = Some(u);
        } else if m3u8.is_none() && other.is_none() {
            other = Some(u);
        }
    }
    if m3u8.is_none() {
        // 站内相对路径的 m3u8
        if let Some(m) = rel_regex().captures(&unescaped) {
            if let Some(full) = join_url(page_url, m.get(1).unwrap().as_str()) {
                m3u8 = Some(full);
            }
        }
    }
    m3u8.or(other)
}

/// [lc-1500] 播放页 → 直链。先 HTTP 正则，没命中走隐藏 WebView 嗅探（Kazumi 同款 JS 钩子）。
/// 返回 {url, referer, ua, via}。
#[tauri::command]
pub async fn webrs_resolve(
    app: AppHandle,
    rule_name: String,
    url: String,
) -> Result<Value, String> {
    let rules = load_rules(&app).await?;
    let rule = find_rule(&rules, &rule_name)?.clone();
    let mut ua = effective_ua(&rule);
    let referer = rule_referer(&rule);
    // [lc-1748] 回传给播放器的 Referer 用「仅显式配置」口径（play_referer），
    // 与 Kazumi 的播放头一致；页面请求仍用 rule_referer（baseURL 兜底）。
    let mut out_referer = play_referer(&rule);

    // TVBox T4 / drpy 源：先经对应引擎把 `t4play://` 解析为直链或待嗅探播放页
    let mut resolved_target = url.clone();
    if let Some(ani_cfg) = &rule.animeko_config {
        let r = crate::animeko_source::resolve_play(ani_cfg, &url).await?;
        if !r.needs_parse {
            crate::libmpv::trace(&format!("[webrs] Animeko 直出: {}", r.url));
            return Ok(json!({ "url": r.url, "referer": r.referer, "ua": r.ua, "via": "animeko" }));
        }
        resolved_target = r.url;
        ua = r.ua;
        out_referer = r.referer;
    } else if let Some(tb) = &rule.tvbox_config {
        if tb.kind == "t4" {
            let r = crate::tvbox_t4::resolve_play(&tb.api, &tb.ext, &url, &ua, &out_referer).await?;
            if !r.needs_parse {
                crate::libmpv::trace(&format!("[webrs] T4 直出: {}", r.url));
                return Ok(json!({ "url": r.url, "referer": r.referer, "ua": r.ua, "via": "t4" }));
            }
            resolved_target = r.url;
            ua = r.ua;
            out_referer = r.referer;
        } else if tb.kind == "drpy" {
            let r = crate::tvbox_drpy::resolve_play(&app, &tb.api, &tb.ext, &url, &ua, &out_referer).await?;
            if !r.needs_parse {
                crate::libmpv::trace(&format!("[webrs] drpy 直出: {}", r.url));
                return Ok(json!({ "url": r.url, "referer": r.referer, "ua": r.ua, "via": "drpy" }));
            }
            resolved_target = r.url;
            ua = r.ua;
            out_referer = r.referer;
        }
    }

    let page_url = join_url(&rule.base_url, &resolved_target).ok_or("播放页 URL 无效")?;
    // 青空次元（sorani）：优先走官方播放 API 直取 m3u8 直链（免 webview 嗅探）
    if rule.name.eq_ignore_ascii_case("sorani") {
        let play_url = crate::sorani::resolve_episode_play_url(&app, &page_url).await?;
        let r = if out_referer.is_empty() {
            format!("{}/", crate::sorani::SITE_BASE_URL)
        } else {
            out_referer
        };
        crate::libmpv::trace(&format!("[webrs] sorani API 直出: {play_url}"));
        return Ok(json!({ "url": play_url, "referer": r, "ua": ua, "via": "sorani" }));
    }
    // [lc-1606] useLegacyParser：该站的播放器藏在 iframe 里，外层页拿不到直链
    let legacy = rule.use_legacy_parser;

    crate::libmpv::trace(&format!("[webrs] resolve: {page_url}"));

    // [lc-1752] 媒体直链短路：delimited 采集源的选集地址本身就是 m3u8/mp4 直链，
    // 再按播放页抓一遍（m3u8 文本里找不到直链）只会白跑一轮并落进 WebView 嗅探。
    if is_media_direct_url(&page_url) {
        crate::libmpv::trace(&format!("[webrs] 直链透传: {page_url}"));
        return Ok(json!({ "url": page_url, "referer": out_referer, "ua": ua, "via": "direct" }));
    }

    // ── 1) HTTP 直解 ──
    match fetch_text(&page_url, &ua, &referer, &rule.name).await {
        Ok(resp) if resp.status.is_success() => {
            if let Some(hit) = extract_from_html(&resp.body, &page_url) {
                crate::libmpv::trace(&format!("[webrs] HTTP 命中: {hit}"));
                return Ok(json!({ "url": hit, "referer": out_referer, "ua": ua, "via": "http" }));
            }
            // [lc-1606] legacy：外层页没有直链时，取第一个 iframe[src] 再解一次
            if legacy {
                if let Some(inner) = first_iframe_src(&resp.body, &page_url) {
                    crate::libmpv::trace(&format!("[webrs] legacy iframe: {inner}"));
                    if let Ok(r2) = fetch_text(&inner, &ua, &referer, &rule.name).await {
                        if r2.status.is_success() {
                            if let Some(hit) = extract_from_html(&r2.body, &inner) {
                                return Ok(json!({ "url": hit, "referer": out_referer, "ua": ua, "via": "legacy" }));
                            }
                        }
                    }
                }
            }
        }
        Ok(resp) => crate::libmpv::trace(&format!(
            "[webrs] 页面返回 {}（转 WebView 嗅探）",
            resp.status
        )),
        Err(e) => crate::libmpv::trace(&format!("[webrs] 页面拉取失败（转 WebView 嗅探）: {e}")),
    }

    // ── 2) WebView 嗅探（常驻单例窗，进度走 webrs-sniff-status 事件）──
    let mut hit = webview_sniff(&app, &rule.name, &page_url, legacy).await?;
    // legacy 的嗅探回传可能是 iframe 播放页 URL（非直链）—— 再 HTTP 解一次
    if legacy && !is_media_url(&hit) {
        if let Ok(r) = fetch_text(&hit, &ua, &referer, &rule.name).await {
            if r.status.is_success() {
                if let Some(m) = extract_from_html(&r.body, &hit) {
                    hit = m;
                }
            }
        }
    }
    crate::libmpv::trace(&format!("[webrs] WebView 命中: {hit}"));
    Ok(json!({ "url": hit, "referer": out_referer, "ua": ua, "via": "webview" }))
}

/// [lc-1606] 是否为直链媒体（m3u8/mp4/flv）。
pub(super) fn is_media_url(u: &str) -> bool {
    media_regex().is_match(u)
}

/// [lc-1606] 抽页面里第一个 iframe 的 src（useLegacyParser 用，xfdmneo 这类）。
pub(super) fn first_iframe_src(html: &str, base: &str) -> Option<String> {
    let doc = Html::parse_document(html);
    let sel = scraper::Selector::parse("iframe").ok()?;
    for el in doc.select(&sel) {
        if let Some(src) = el.value().attr("src") {
            if let Some(full) = join_url(base, src) {
                if full.starts_with("http") {
                    return Some(full);
                }
            }
        }
    }
    None
}

// ── WebView 嗅探（Kazumi video_webview 的 JS 钩子思路）──

pub(super) const SNIFF_LABEL: &str = SNIFFER_LABEL;
pub(super) const SNIFF_SCHEME: &str = "anibox-sniff";
/// [lc-1747] 嗅探总预算：40s → 20s（用户反馈太久；早退启发式再往下压无活动页面的等待）。
pub(super) const SNIFF_TIMEOUT_SECS: u64 = 20;
/// [lc-1747] 早退窗口：页面 load 完成（readyState=complete）后静默这么久且
/// 零网络活动、零 iframe → 提前失败（详见 sniff_early_exit）。
pub(super) const SNIFF_EARLY_EXIT_AFTER_SECS: f64 = 8.0;

// ── [lc-1622] 嗅探回传：主通道「JS 写全局 + Rust 轮询」──
//
// 背景（真凶）：注入脚本命中直链后走 `<img src="http://127.0.0.1:<beacon>/sniff?u=…">`
// 回传，但**页面 CSP 只管得住页面自己的资源加载**：强 CSP 站点（如 hhplayer 系）
// 只允许 `img-src 'self' data: https:`，`http://127.0.0.1` 的图片被 CSP + mixed-content
// 双重拦死 → 应用收不到 → 解析失败 → 播不了。fetch/sendBeacon 同样吃 connect-src。
//
// 解法：让注入脚本把结果写进**页面全局** `window.__aniboxSniff = {url,ts}`，Rust 侧用
// 宿主的 `eval_with_callback`（见 eval_json，lc-1606 为验证码做的同一套）**定时读取**。
// `ExecuteScript`/`eval` 是宿主行为，**不受页面 CSP 限制** ✓。
//
// 跨 frame：initialization_script 全 frame 注入。每个 frame 命中后 ① 写本 frame 全局；
// ② 尝试 `window.top.postMessage({__aniboxSniff:u}, '*')` 冒泡给主 frame（跨域 postMessage
// 到 top 是允许的，只要求 top 侧有监听）；③ 主 frame 的 message 监听把值落到自己的
// `window.__aniboxSniff`。Rust 只轮询**主 frame** 即可拿到任意 frame 的命中。
//
// 三通道（取先到）：
//   ① 全局变量 + Rust 轮询 —— 主通道，**不受页面 CSP 限制**（跨域 frame 靠 postMessage 冒泡）；
//   ② 本地 beacon（image/fetch/sendBeacon）—— 页面/iframe 无 CSP 时必达，强 CSP 站点会被拦；
//   ③ anibox-sniff:// 伪导航（on_navigation 拦截）—— 兜底。
//
// [lc-1747] 单例化改造：这段脚本改为**无任务参数**（beacon 端口进程级固定），作为
// initialization_script 在建窗时装一次、每次导航由 WebView2 自动重放——这是常驻单例
// 复用嗅探窗的核心前提。原先按任务注入的两处差异改为**运行期状态**，由 Rust 轮询读取：
//   · `window.__aniboxSniffNet` —— 网络活动计数（XHR.open / Response.text 每次调用 +1，
//     跨 frame 经 postMessage `{__aniboxSniffNetBump:1}` 冒泡到主 frame 累加），
//     供早退启发式判定「连非 m3u8 的网络活动都没有」；
//   · `window.__aniboxSniffIframe` —— 首个非媒体 iframe 的绝对 URL（原 legacy 模式下
//     JS 直接回传 iframe 页 URL，现在恒记录、由 Rust 侧按本任务的 legacy 标志消费）。
pub(super) fn sniff_script(beacon_port: u16) -> String {
    r#"(function () {
  // __aniboxSniffInit 防同 frame 重复注入；__aniboxSniff 是给 Rust 轮询读的结果对象。
  if (window.__aniboxSniffInit) return;
  window.__aniboxSniffInit = true;
  window.__aniboxSniffNet = 0;
  var done = false;
  var seen = {};
  var BEACON = 'http://127.0.0.1:PORT/sniff?u=';
  // [lc-1622] 主 frame 监听子 frame 冒泡：跨域 iframe 里命中的直链 / 网络计数经
  // postMessage 冒泡上来。（本监听在每个 frame 都会装，但只有主 frame 会真正收到
  // top 定向的 message。）
  try {
    window.addEventListener('message', function (ev) {
      try {
        var d = ev && ev.data;
        if (d && typeof d.__aniboxSniff === 'string' && d.__aniboxSniff) {
          if (!(window.__aniboxSniff && window.__aniboxSniff.url)) {
            window.__aniboxSniff = { url: d.__aniboxSniff, ts: Date.now() };
          }
        } else if (d && d.__aniboxSniffNetBump) {
          window.__aniboxSniffNet = (window.__aniboxSniffNet || 0) + 1;
        }
      } catch (e) {}
    });
  } catch (e) {}
  // 网络活动计数（bump）：XHR.open / fetch / Response.text 每次调用 +1，并冒泡给主 frame。
  // [lc-1748] fetch 也计数并顺手按 URL 命中（部分播放器全走 fetch，XHR 钩子扫不到）。
  function bump() {
    try { window.__aniboxSniffNet = (window.__aniboxSniffNet || 0) + 1; } catch (e) {}
    try { if (window.top && window.top !== window) window.top.postMessage({ __aniboxSniffNetBump: 1 }, '*'); } catch (e) {}
  }
  // 统一回传（仅媒体直链；prestrain 广告页排除）。
  function deliver(u) {
    if (!u || typeof u !== 'string' || done) return false;
    if (!/^https?:\/\//i.test(u)) return false;
    var l = u.toLowerCase();
    if (/googleads|googlesyndication|adtrafficquality|doubleclick/.test(l)) return false;
    if (/prestrain\.html|prestrain%2ehtml/.test(l)) return false;
    if (!/\.(m3u8|mp4|flv)(\?|#|$)/i.test(l)) return false;
    if (seen[u]) return false;
    seen[u] = 1;
    done = true;
    // ① 主通道：写本 frame 全局 —— Rust 用宿主 eval 轮询读，**不受页面 CSP 限制**
    try { window.__aniboxSniff = { url: u, ts: Date.now() }; } catch (e) {}
    // ② 冒泡到主 frame（跨域 postMessage 到 top 合法）—— 子 frame 命中靠这条到 top
    try { if (window.top && window.top !== window) window.top.postMessage({ __aniboxSniff: u }, '*'); } catch (e) {}
    var q = encodeURIComponent(u);
    // ③ 次要通道：本地 beacon（页面/iframe 无 CSP 时必达；强 CSP 站点会被拦）
    try { new Image().src = BEACON + q; } catch (e) {}
    try { fetch(BEACON + q, { mode: 'no-cors' }).catch(function () {}); } catch (e) {}
    try { navigator.sendBeacon && navigator.sendBeacon(BEACON + q); } catch (e) {}
    // ④ 兜底：伪导航（on_navigation 拦截 anibox-sniff://）
    var nav = 'anibox-sniff://found?u=' + q;
    try { window.top.location.href = nav; return true; } catch (e) {}
    try { location.href = nav; } catch (e) {}
    return true;
  }
  // [lc-1747] legacy（useLegacyParser）支持：单例脚本无任务参数，无法在 JS 侧按规则切换
  // 「回传 iframe 页 URL」的行为，改为恒记录首个非媒体 iframe 的绝对 URL（不置 done、
  // 不回传），Rust 轮询到后按本任务的 legacy 标志消费。
  function noteIframe(src) {
    try {
      if (window.__aniboxSniffIframe) return;
      var abs = new URL(src, location.href).href;
      if (!/\.(m3u8|mp4|flv)(\?|#|$)/i.test(abs)) window.__aniboxSniffIframe = abs;
    } catch (e) {}
  }
  // XHR（Kazumi 同款）：open 时按 URL 命中（hls.js 拉 m3u8 清单必经之路），
  // load 后再查响应体是否 #EXTM3U 开头（覆盖无扩展名的动态清单接口）
  try {
    var oo = XMLHttpRequest.prototype.open;
    XMLHttpRequest.prototype.open = function (m, u) {
      var self = this, u0 = u;
      bump();
      try { deliver(u0); } catch (e) {}
      this.addEventListener('load', function () {
        try {
          if (self.responseText && self.responseText.trim().indexOf('#EXTM3U') === 0) {
            deliver(self.responseURL || u0);
          }
        } catch (e) {}
      });
      return oo.apply(this, arguments);
    };
  } catch (e) {}
  // fetch（Kazumi 同款）：Response.text 响应体 #EXTM3U 开头 → this.url
  try {
    if (window.Response) {
      var ot = Response.prototype.text;
      Response.prototype.text = function () {
        var p = ot.apply(this, arguments);
        var self = this;
        bump();
        try {
          p.then(function (t) {
            try { if (t && t.trim().indexOf('#EXTM3U') === 0) deliver(self.url || ''); } catch (e) {}
          });
        } catch (e) {}
        return p;
      };
    }
  } catch (e) {}
  // [lc-1748] fetch 本体也挂：调用时按 URL 命中（对齐 XHR.open 的做法）。
  // 只hook 主 frame 的 window.fetch；跨域 iframe 由 initialization_script 各自注入。
  try {
    if (window.fetch) {
      var off_ = window.fetch;
      window.fetch = function (input, init) {
        try {
          var fu = typeof input === 'string' ? input : (input && input.url) || '';
          bump();
          deliver(fu);
        } catch (e) {}
        return off_.apply(this, arguments);
      };
    }
  } catch (e) {}
  // [lc-1748] 静音隐藏窗：嗅探窗继承了主窗口的 --autoplay-policy=no-user-gesture-required
  //（lc-1613 建窗参数对齐是红线，动不得），页面播放器会**自动开播出声** —— 用户听到
  // 「有声音但播放器拉不起来」（嗅探没截到直链时 mpv 根本没起）。对齐 Kazumi 的
  // mediaPlaybackRequiresUserGesture:true 思路：JS 侧把所有媒体元素静音 + 暂停。
  // 静音/暂停不影响网络钩子（清单请求在播放器初始化时就已发出，deliver 照常命中）。
  function quietMedia() {
    try {
      var me = document.querySelectorAll('video,audio');
      for (var q = 0; q < me.length; q++) {
        try {
          me[q].muted = true;
          if (!me[q].paused) me[q].pause();
        } catch (e) {}
      }
    } catch (e) {}
  }
  // video/source 标签扫描 + 轮询兜底（Kazumi 的 timer scan 同款）
  function scan() {
    if (done) return;
    try {
      var els = document.querySelectorAll('video,source');
      for (var i = 0; i < els.length; i++) {
        var s1 = els[i].getAttribute('src') || '';
        if (s1.indexOf('blob:') === 0) continue;
        deliver(s1);
        deliver(els[i].src || '');
      }
    } catch (e) {}
    try {
      // 页面 JS 里的直链常被写成 https:\/\/…（\/ 转义），先归一化再匹配
      var flat = document.documentElement.innerHTML.split('\\/').join('/');
      var m = flat.match(/https?:\/\/[^"'\\\s<>]{8,300}?\.m3u8(?:\?[^"'\\\s<>]{0,200})?/i);
      if (m) deliver(m[0]);
      var m2 = flat.match(/["'](\/[^"'\\\s<>]{4,200}?\.m3u8[^"'\\\s<>]{0,100})["']/i);
      if (m2) deliver(location.origin + m2[1]);
    } catch (e) {}
    // [lc-1747] iframe 记录（原 legacy 分支改恒记录；Rust 侧按任务 legacy 标志消费）
    try {
      var ifs = document.querySelectorAll('iframe');
      for (var j = 0; j < ifs.length; j++) {
        var s = ifs[j].getAttribute('src') || ifs[j].src || '';
        if (s) noteIframe(s);
      }
    } catch (e) {}
  }
  quietMedia();
  scan();
  var iv = setInterval(function () {
    quietMedia();
    if (done) { clearInterval(iv); return; }
    scan();
  }, 900);
  setTimeout(function () { clearInterval(iv); }, 60000);
})();
"#
    .replace("PORT", &beacon_port.to_string())
}

/// 本地嗅探回传 beacon：嗅探 JS 命中直链后向 `http://127.0.0.1:<port>/sniff?u=<url>`
/// 发请求（image/fetch/sendBeacon 三连），这里收下转交等待者。比伪导航可靠 ——
/// WebView2 对未知 scheme 的 location.href 未必触发顶层 NavigationStarting。
pub(super) static BEACON_PORT: OnceLock<u16> = OnceLock::new();

// ── [lc-1747] 嗅探结果统一槽 ──
//
// 三个回传通道（伪导航 / beacon / Rust eval 轮询命中）全部汇到这里；当前嗅探任务
// 把 receiver 挂上来，任务结束摘除。**单例常驻窗的关键前提**：窗的 on_navigation
// 闭包在建窗时绑定一次，不能捕获任务态（旧实现闭包捕获当次任务的 tx，窗每次新建
// 才成立）；改为引用本静态槽后，窗与任务解耦，复用永久有效。
pub(super) type SniffResultTx = std::sync::mpsc::Sender<Result<String, String>>;
pub(super) static SNIFF_RESULT_TX: OnceLock<std::sync::Mutex<Option<SniffResultTx>>> = OnceLock::new();

pub(super) fn sniff_result_slot() -> &'static std::sync::Mutex<Option<SniffResultTx>> {
    SNIFF_RESULT_TX.get_or_init(|| std::sync::Mutex::new(None))
}

/// 向当前嗅探任务回传一个结果（无任务在等时静默丢弃）。
pub(super) fn sniff_result_send(v: Result<String, String>) {
    if let Some(tx) = sniff_result_slot()
        .lock()
        .ok()
        .and_then(|g| g.clone())
    {
        let _ = tx.send(v);
    }
}

/// [lc-1747] 嗅探任务锁：同一时刻只有一个嗅探任务在用常驻窗，后来者**排队等待**
/// （旧 SniffGuard 直接拒绝第二次解析；单例窗 + 排队后，连续点几个视频不再报
/// 「已有一次直链解析在进行中」，而是依次完成）。tokio Mutex 的 RAII 守卫保证
/// 早退 / panic 展开都会释放。
pub(super) fn sniff_task_lock() -> &'static tokio::sync::Mutex<()> {
    static LOCK: OnceLock<tokio::sync::Mutex<()>> = OnceLock::new();
    LOCK.get_or_init(|| tokio::sync::Mutex::new(()))
}

/// [lc-1747] 撤销嗅探等待者登记（任务收尾时调用；beacon / 伪导航随后的回传被静默丢弃）。
pub(super) fn reset_sniff_waiters() {
    if let Ok(mut g) = sniff_result_slot().lock() {
        *g = None;
    }
}

/// [lc-1747] 嗅探早退启发式（纯函数，单测覆盖）：
/// 页面 load 完成（readyState=complete）后满 `SNIFF_EARLY_EXIT_AFTER_SECS` 秒且
/// ① 零网络活动（`__aniboxSniffNet == 0`，连非 m3u8 的 XHR/Response 请求都没有 ——
///   播放器一定会拉清单 / 配置，零网络说明根本没有播放器在跑）；
/// ② 页面无 iframe（播放器 iframe / 嵌套页都算「有动静」，保守不早退）；
/// ③ 尚未命中直链
/// → 提前失败，不再空等满 20s。
pub(super) fn sniff_early_exit(complete_for_secs: Option<f64>, net: u64, iframes: usize, has_hit: bool) -> bool {
    match complete_for_secs {
        Some(s) if s >= SNIFF_EARLY_EXIT_AFTER_SECS => net == 0 && iframes == 0 && !has_hit,
        _ => false,
    }
}

/// [lc-1747] `webrs-sniff-status` 事件（跨模块契约，事件名与 payload 字段钉死不许偏）：
/// `{ rule: string, url: string, status: "loading" | "hooked" | "hit" | "timeout" | "failed", message?: string }`
pub(super) fn emit_sniff_status(app: &AppHandle, rule: &str, url: &str, status: &str, message: Option<&str>) {
    let _ = app.emit(
        "webrs-sniff-status",
        json!({
            "rule": rule,
            "url": url,
            "status": status,
            "message": message.unwrap_or(""),
        }),
    );
}

pub(super) fn ensure_beacon() -> Result<u16, String> {
    if let Some(p) = BEACON_PORT.get() {
        return Ok(*p);
    }
    // [lc-1560] 22347 让给弹幕 shim（uosc_danmaku 的 Lua 硬编码该端口，
    // 见 main.lua / menu.lua / extra.lua 的 127.0.0.1:22347 调用）——嗅探 beacon
    // 从 22348 起找，避免两个本地服务抢同一端口。
    for port in [22348u16, 22349, 22350] {
        let Ok(listener) = std::net::TcpListener::bind(("127.0.0.1", port)) else {
            continue;
        };
        let _ = BEACON_PORT.set(port);
        std::thread::spawn(move || {
            for conn in listener.incoming() {
                let Ok(mut sock) = conn else { continue };
                let mut buf = [0u8; 4096];
                let n = std::io::Read::read(&mut sock, &mut buf).unwrap_or(0);
                let req = String::from_utf8_lossy(&buf[..n]);
                // 请求行：GET /sniff?u=<encoded>&… HTTP/1.1
                if let Some(line) = req.lines().next() {
                    if let Some(path) = line.split_whitespace().nth(1) {
                        if let Some(qs) = path.split_once('?').map(|(_, q)| q) {
                            for kv in qs.split('&') {
                                if let Some(v) = kv.strip_prefix("u=") {
                                    let url = urlencoding::decode(v)
                                        .map(|s| s.to_string())
                                        .unwrap_or_default();
                                    if !url.is_empty() {
                                        // [lc-1747] 直接进统一结果槽（beacon 线程与
                                        // 伪导航闭包、Rust 轮询三通道同槽）
                                        sniff_result_send(Ok(url));
                                    }
                                    break;
                                }
                            }
                        }
                    }
                }
                let _ = std::io::Write::write_all(
                    &mut sock,
                    b"HTTP/1.1 204 No Content\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
                );
            }
        });
        crate::libmpv::trace(&format!("[webrs] 嗅探 beacon 监听 127.0.0.1:{port}"));
        return Ok(port);
    }
    Err("嗅探回传端口（22347-22349）全部被占用".into())
}

// ── [lc-1613] 建窗基建（对齐主窗口 browser args、失败换 label 重试、交不回自毁握手）
//    已随 [lc-1747] 单例化迁至 webrs_webview.rs（create_hidden_webview 等）。 ──

/// 隐藏 WebView 加载播放页，等待直链回传。三通道（取先到）：
/// ① [lc-1622] 注入脚本写页面全局 `window.__aniboxSniff`，本函数用宿主 eval 轮询
///    **主 frame** 读取 —— **不受页面 CSP 限制**，强 CSP 站点靠它；跨域 frame 命中的值
///    由脚本 postMessage 冒泡到 top 后落进主 frame 全局。
/// ② 本地 beacon（嗅探 JS 的 image/fetch/sendBeacon 三连，页面/iframe 无 CSP 时必达）
/// ③ 伪导航 anibox-sniff://（on_navigation 拦截，兜底）
/// JS hook 注入全 frame（WebView2 AddScriptToExecuteOnDocumentCreated 覆盖 iframe）。
///
/// [lc-1747] 单例化：窗懒创建常驻（`ensure_persistent`），任务结束只**泊车**（导航
/// about:blank 释放页面资源）不销毁，App 退出统一清理；窗意外死亡时下次任务自动重建。
/// 并发任务在 `sniff_task_lock` 上**排队**（旧 SniffGuard 直接拒绝第二次）。
/// 进度经 `webrs-sniff-status` 事件上报；总预算 20s，另有「load 完成后 8s 零网络活动」
/// 的早退启发式（sniff_early_exit）。
pub(super) async fn webview_sniff(
    app: &AppHandle,
    rule_name: &str,
    page_url: &str,
    legacy: bool,
) -> Result<String, String> {
    use std::sync::mpsc;

    // [lc-1747] 任务级排队：窗忙则等待（RAII 守卫，早退 / panic 展开都会释放）
    let _task_guard = sniff_task_lock().lock().await;

    let beacon_port = ensure_beacon()?;
    emit_sniff_status(app, rule_name, page_url, "loading", None);

    // 本任务的回传 receiver 挂上全局槽：伪导航 / beacon / Rust 轮询三通道都往这里发
    let (tx, rx) = mpsc::channel::<Result<String, String>>();
    {
        let mut slot = sniff_result_slot().lock().map_err(|e| e.to_string())?;
        // 正常情况前一任务已摘除；防御性覆盖（旧等待者的 rx 已 drop，其 recv 立即 Err）
        *slot = Some(tx);
    }

    // 目标 URL 无效则直接失败，不必动窗
    let target = match Url::parse(page_url) {
        Ok(u) => u,
        Err(_) => {
            reset_sniff_waiters();
            let e = format!("播放页 URL 无效: {page_url}");
            emit_sniff_status(app, rule_name, page_url, "failed", Some(&e));
            return Err(e);
        }
    };

    // 建窗闭包（仅首次建窗 / 窗死亡重建时被调用）：
    // · initialization_script 是**无任务参数**的嗅探钩子 —— WebView2 的
    //   AddScriptToExecuteOnDocumentCreated 对每次导航的新文档自动重放，
    //   单例窗复用时每次导航都等于重新装钩子（load 前后全覆盖）；
    // · on_navigation 只引用全局结果槽、不捕获任务态 —— 闭包随窗一次绑定、永久有效；
    // · [lc-1613] 必须与主窗口传**完全相同**的 additionalBrowserArgs（0x8007139F 对齐，
    //   红线逻辑，见 webrs_webview.rs）。
    let script = sniff_script(beacon_port);
    let target_make = target.clone();
    let make = move |app: &AppHandle, label: &str| {
        let mut b = tauri::webview::WebviewWindowBuilder::new(
            app,
            label,
            tauri::WebviewUrl::External(target_make.clone()),
        )
        .title("AniBox 资源解析")
        .visible(false)
        .initialization_script(&script)
        .user_agent(WEBVIEW_UA)
        .on_navigation(move |u| {
            if u.scheme() == SNIFF_SCHEME {
                for (_, v) in u.query_pairs() {
                    if !v.is_empty() {
                        sniff_result_send(Ok(v.to_string()));
                    }
                }
                return false; // 取消这次伪导航，页面保持原状
            }
            true
        });
        if let Some(args) = main_window_browser_args(app) {
            b = b.additional_browser_args(&args);
        }
        b.build().map(|_| ())
    };

    let (label, created) = match ensure_persistent(app, SNIFF_LABEL, make).await {
        Ok(v) => v,
        Err(e) => {
            reset_sniff_waiters();
            let e = format!("创建嗅探 WebView 失败: {e}");
            emit_sniff_status(app, rule_name, page_url, "failed", Some(&e));
            return Err(e);
        }
    };
    // 复用路径：导航到本任务目标页（initialization_script 随导航自动重放 = 重新装钩子）
    if !created {
        let Some(w) = app.get_webview_window(&label) else {
            reset_sniff_waiters();
            let e = "嗅探窗在复用时丢失".to_string();
            emit_sniff_status(app, rule_name, page_url, "failed", Some(&e));
            return Err(e);
        };
        if let Err(e) = w.navigate(target) {
            reset_sniff_waiters();
            let e = format!("嗅探窗导航失败: {e}");
            emit_sniff_status(app, rule_name, page_url, "failed", Some(&e));
            return Err(e);
        }
    }

    // [lc-1622] 主通道：宿主侧定时 eval 读**主 frame** 的聚合状态
    // （命中直链 / 钩子就位 / 网络计数 / iframe 记录 / readyState / iframe 数）。
    // ExecuteScript/eval 是宿主行为，**不受页面 CSP（img-src / connect-src）限制** ——
    // 这正是「强 CSP 源站把本地 beacon 图片拦死」的正解。子 frame 命中/计数由脚本
    // postMessage 冒泡到 top（见 sniff_script），故只需轮询主 frame。
    let app_poll = app.clone();
    let label_poll = label.clone();
    let rule_poll = rule_name.to_string();
    let url_poll = page_url.to_string();
    let legacy_poll = legacy;
    let poll_handle = tokio::spawn(async move {
        let deadline =
            std::time::Instant::now() + std::time::Duration::from_secs(SNIFF_TIMEOUT_SECS);
        let mut hooked_seen = false;
        let mut complete_at: Option<std::time::Instant> = None;
        let mut eval_dead_streak = 0u32;
        loop {
            if std::time::Instant::now() >= deadline {
                break;
            }
            // 与验证流程同一节奏（350ms 档），首次略等一下让页面开始跑
            tokio::time::sleep(std::time::Duration::from_millis(300)).await;
            let Some(w) = app_poll.get_webview_window(&label_poll) else {
                break; // 窗已不在（收尾泊车竞争 / 异常）→ 轮询自然退出
            };
            let Some(raw) = eval_json(
                &w,
                r#"JSON.stringify({
                    url: (window.__aniboxSniff && window.__aniboxSniff.url) || '',
                    init: !!window.__aniboxSniffInit,
                    net: window.__aniboxSniffNet || 0,
                    iframe: window.__aniboxSniffIframe || '',
                    iframes: document.querySelectorAll('iframe').length,
                    rs: document.readyState
                })"#,
            )
            .await
            else {
                // 窗在但 eval 连续不可用（WebView 内容进程死亡）→ 判坏窗：本任务报错，
                // 窗留给下次任务由 ensure_persistent 重建（自愈路径，不再销毁-重建抖动）
                eval_dead_streak += 1;
                if eval_dead_streak >= 20 {
                    sniff_result_send(Err(
                        "嗅探窗无响应（WebView 可能已崩溃），本次解析失败".into(),
                    ));
                    return;
                }
                continue;
            };
            eval_dead_streak = 0;
            let Ok(v) = serde_json::from_str::<Value>(&raw) else {
                continue;
            };
            let hit = v.get("url").and_then(|s| s.as_str()).unwrap_or("");
            let init = v.get("init").and_then(|b| b.as_bool()).unwrap_or(false);
            let net = v.get("net").and_then(|n| n.as_u64()).unwrap_or(0);
            let iframe_hit = v.get("iframe").and_then(|s| s.as_str()).unwrap_or("");
            let iframes = v.get("iframes").and_then(|n| n.as_u64()).unwrap_or(0) as usize;
            let rs = v.get("rs").and_then(|s| s.as_str()).unwrap_or("");
            if init && !hooked_seen {
                hooked_seen = true;
                emit_sniff_status(&app_poll, &rule_poll, &url_poll, "hooked", None);
            }
            if !hit.is_empty() {
                crate::libmpv::trace(&format!("[webrs] 轮询命中（{label_poll}）: {hit}"));
                sniff_result_send(Ok(hit.to_string()));
                return;
            }
            // [lc-1747] legacy 任务：直链零命中但记录到非媒体 iframe 页 → 以 iframe URL
            // 作为嗅探结果返回（外层 webrs_resolve 会再 HTTP 解一次，对齐 lc-1606 行为）
            if legacy_poll && !iframe_hit.is_empty() {
                crate::libmpv::trace(&format!(
                    "[webrs] 轮询取 iframe 播放页（legacy，{label_poll}）: {iframe_hit}"
                ));
                sniff_result_send(Ok(iframe_hit.to_string()));
                return;
            }
            if rs == "complete" && complete_at.is_none() {
                complete_at = Some(std::time::Instant::now());
            }
            if let Some(t0) = complete_at {
                let secs = std::time::Instant::now().duration_since(t0).as_secs_f64();
                if sniff_early_exit(Some(secs), net, iframes, !hit.is_empty()) {
                    crate::libmpv::trace(&format!(
                        "[webrs] 嗅探早退（{label_poll}）：load 完成 {secs:.0}s 零网络活动零 iframe"
                    ));
                    sniff_result_send(Err(
                        "嗅探早退：页面加载完成 8 秒内没有任何网络请求，该页面大概没有可解析的播放器".into(),
                    ));
                    return;
                }
            }
        }
    });

    // 等结果（与轮询同预算 20s）
    let wait = tokio::task::spawn_blocking(move || {
        rx.recv_timeout(std::time::Duration::from_secs(SNIFF_TIMEOUT_SECS))
    })
    .await
    .map_err(|e| format!("嗅探等待失败: {e}"));

    // 收尾：停轮询 + 摘等待者 + 泊车（导航 about:blank 释放页面资源，**窗保留复用**）
    poll_handle.abort();
    reset_sniff_waiters();
    park_webview(app, &label);

    match wait {
        Ok(Ok(Ok(url))) => {
            crate::libmpv::trace(&format!("[webrs] 嗅探命中（{label}）: {url}"));
            emit_sniff_status(app, rule_name, page_url, "hit", None);
            Ok(url)
        }
        Ok(Ok(Err(e))) => {
            emit_sniff_status(app, rule_name, page_url, "failed", Some(&e));
            Err(e)
        }
        Ok(Err(_)) => {
            // [lc-1618] 埋点：嗅探超时是最常见的「在线源播不了」成因（页面没截到直链 /
            // 需验证 / 加密方案不支持），过去只把文案冒给前端、日志里没有对应记录。
            crate::libmpv::trace(&format!(
                "[webrs] 嗅探超时（{label}）{}s 内未截到视频流 —— 页面可能需验证 / 加密方案不支持",
                SNIFF_TIMEOUT_SECS
            ));
            let msg = format!(
                "嗅探超时（{SNIFF_TIMEOUT_SECS}s 内没截到视频流）——该站点可能需要验证或用了不支持的加密方案，换一个源试试"
            );
            emit_sniff_status(app, rule_name, page_url, "timeout", Some(&msg));
            Err(msg)
        }
        Err(e) => {
            emit_sniff_status(app, rule_name, page_url, "failed", Some(&e));
            Err(e)
        }
    }
}
// ───────────────────────── [lc-1606] 反爬验证流程 ─────────────────────────
//
// 对齐 Kazumi `captcha_verification_service.dart` + `captcha_webview_windows_impl.dart`：
// 用隐藏 WebView 加载搜索页，按 captchaType 完成验证，再统一收尾（收割 cookie + UA +
// HTML、泊车窗口），随后前端自动重试检索（此时 cookie 已在内存 jar 里）。
// 三型：1 图片验证码（抓图 → 前端输入 → 回填提交）；2 自动点击按钮；3 自定义 JS。
//
// [lc-1747] 单例化：验证窗是常驻单例（webrs-captcha），**不再每次建/销**。
// 与嗅探窗的关键差异：验证脚本按规则配置不同（IMG/INPUT/BTN/TYPE），**不能**进
// initialization_script（建窗一次绑定、无法按任务切换），改为「导航后 eval 注入 +
// 轮询补注」——脚本是 DOM 扫描器 + MutationObserver 而非网络猴补，晚 1-2 个 tick
// 注入无损；轮询里发现 `window.__aniboxCaptcha` 缺失就再注一次（幂等），SPA / 慢加载
// 页面在 load 前后都能覆盖。双向通信沿用 `eval_with_callback` 轮询
// `window.__aniboxCaptcha` 状态对象（避开 CSP 对本地 beacon 的限制）。
// 另有可见窗手动验证兜底（webrs_captcha_visible）：隐藏窗自动验证兜不住的场景
// （如复杂 Cloudflare 交互挑战），把单例窗显示出来让用户手动过。

/// 取消原因码（[lc-1624]）：区分「用户主动取消 / 被新会话顶掉」——两者都**不是验证失败**，
/// 不该用「人机验证失败」的文案糊到用户脸上（这正是用户报的「失败 · dalvdm：已取消」）。
pub(super) const CAPTCHA_CANCEL_NONE: u8 = 0;
pub(super) const CAPTCHA_CANCEL_USER: u8 = 1;
pub(super) const CAPTCHA_CANCEL_SUPERSEDED: u8 = 2;

/// 当前验证会话（同一时刻只允许一个）。
pub(super) struct CaptchaHandle {
    pub(super) rule: String,
    pub(super) label: String,
    /// 0=进行中；1=用户取消；2=被新会话顶掉（见上面的常量）
    pub(super) cancel: Arc<AtomicU8>,
}

pub(super) static CAPTCHA_SESSION: OnceLock<std::sync::Mutex<Option<CaptchaHandle>>> = OnceLock::new();
/// [lc-1624] 串行化「发起验证」：两次并发发起会各自建窗、互相顶掉，且后注册的覆盖会话，
/// 先注册的那个 flow 会一直跑到超时（窗还泄漏）。整段持锁，保证同一时刻只有一个会话在建立。
pub(super) static CAPTCHA_START_LOCK: OnceLock<tokio::sync::Mutex<()>> = OnceLock::new();

pub(super) fn captcha_start_lock() -> &'static tokio::sync::Mutex<()> {
    CAPTCHA_START_LOCK.get_or_init(|| tokio::sync::Mutex::new(()))
}

pub(super) fn captcha_session() -> &'static std::sync::Mutex<Option<CaptchaHandle>> {
    CAPTCHA_SESSION.get_or_init(|| std::sync::Mutex::new(None))
}

/// 注入到验证页的脚本：维护 `window.__aniboxCaptcha = {status,image,log,url}`。
/// status: idle/found/clicked/submitted/done/fail。按 captchaType 走不同分支。
pub(super) fn captcha_script(cfg: &AntiCrawlerConfig) -> String {
    let img = serde_json::to_string(&cfg.captcha_image).unwrap_or_else(|_| "\"\"".into());
    let input = serde_json::to_string(&cfg.captcha_input).unwrap_or_else(|_| "\"\"".into());
    let btn = serde_json::to_string(&cfg.captcha_button).unwrap_or_else(|_| "\"\"".into());
    let head = r#"(function () {
  try {
    if (window.__aniboxCaptcha) return;
    var st = { status: 'idle', image: '', log: '', url: location.href, submitted: false };
    window.__aniboxCaptcha = st;
    var IMG = __IMG__, INPUT = __INPUT__, BTN = __BTN__, TYPE = __TYPE__;
    function evalX(xp) {
      try { var r = document.evaluate(xp, document, null, XPathResult.FIRST_ORDERED_NODE_TYPE, null); return r.singleNodeValue; }
      catch (e) { return null; }
    }
    function setStatus(s) { st.status = s; }
    function startDisappear(xp) {
      if (st._obs) return;
      try {
        st._obs = new MutationObserver(function () {
          if (!evalX(xp)) { try { st._obs.disconnect(); } catch (e) {} st._obs = null; setStatus('done'); }
        });
        st._obs.observe(document.documentElement, { childList: true, subtree: true, attributes: true });
      } catch (e) {}
    }
    function capture(img, cb) {
      function go() {
        try {
          var c = document.createElement('canvas');
          c.width = img.naturalWidth || img.width || 120;
          c.height = img.naturalHeight || img.height || 40;
          c.getContext('2d').drawImage(img, 0, 0);
          cb(c.toDataURL('image/png'));
        } catch (e) { cb(null); }
      }
      if (img.complete && img.naturalWidth > 0) go();
      else { img.addEventListener('load', go); img.addEventListener('error', function () { cb(null); }); }
    }
    function tick() {
      st.url = location.href;
      if (TYPE === 1) {
        var im = evalX(IMG);
        if (im) {
          startDisappear(IMG);
          if (!st.image) capture(im, function (d) { if (d) { st.image = d; setStatus('found'); } });
        }
      } else if (TYPE === 2) {
        var b = evalX(BTN);
        if (b && st.status !== 'clicked' && st.status !== 'done') {
          try { b.click(); } catch (e) {}
          setStatus('clicked');
          startDisappear(BTN);
        }
      }
    }
"#;
    let tail = if cfg.captcha_type == 3 {
        // type3：注入规则脚本，暴露 window.KazumiCaptcha 桥；脚本返回 true 或调 done() 即通过
        r#"    try {
      window.KazumiCaptcha = {
        log: function (m) { st.log = 'JS:' + String(m); },
        clicked: function () { setStatus('clicked'); },
        done: function () { setStatus('done'); },
        fail: function (m) { st.log = 'fail:' + String(m); setStatus('fail'); }
      };
      var __r = (function () {
__SCRIPT__
      })();
      if (__r === true) setStatus('done');
    } catch (e) { st.log = 'err:' + (e && e.message ? e.message : e); setStatus('fail'); }
"#
        .replace("__SCRIPT__", cfg.captcha_script.trim())
    } else {
        r#"    tick();
    st._iv = setInterval(function () {
      try { if (st.status === 'done') { clearInterval(st._iv); return; } tick(); } catch (e) {}
    }, 500);
"#
        .to_string()
    };
    let end = "  } catch (e) {}\n})();\n";
    format!("{head}{tail}{end}")
        .replace("__IMG__", &img)
        .replace("__INPUT__", &input)
        .replace("__BTN__", &btn)
        .replace("__TYPE__", &cfg.captcha_type.to_string())
}

/// type1 提交脚本：native value setter 写值 + 派发 input/change + 点提交按钮
/// （对齐 Kazumi `submitCaptchaInteract`）。
pub(super) fn captcha_submit_script(cfg: &AntiCrawlerConfig, code: &str) -> String {
    let input = serde_json::to_string(&cfg.captcha_input).unwrap_or_else(|_| "\"\"".into());
    let btn = serde_json::to_string(&cfg.captcha_button).unwrap_or_else(|_| "\"\"".into());
    let code = serde_json::to_string(code).unwrap_or_else(|_| "\"\"".into());
    r#"(function () {
  function evalX(xp) {
    try { var r = document.evaluate(xp, document, null, XPathResult.FIRST_ORDERED_NODE_TYPE, null); return r.singleNodeValue; }
    catch (e) { return null; }
  }
  var input = evalX(__INPUT__);
  if (input) {
    try {
      input.focus();
      var d = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value');
      d.set.call(input, __CODE__);
      input.dispatchEvent(new Event('input', { bubbles: true }));
      input.dispatchEvent(new Event('change', { bubbles: true }));
    } catch (e) {}
  }
  var b = evalX(__BTN__);
  if (b) { try { b.click(); } catch (e) {} }
  if (window.__aniboxCaptcha) {
    window.__aniboxCaptcha.image = '';
    window.__aniboxCaptcha.status = 'submitted';
    window.__aniboxCaptcha.submitted = true;
  }
  return true;
})();"#
        .replace("__INPUT__", &input)
        .replace("__BTN__", &btn)
        .replace("__CODE__", &code)
}

/// [lc-1624] 撤销当前验证会话（置取消标志 + 泊车窗）。
/// `reason` 用上面的 CANCEL_* 常量，让正在跑的 flow 能区分「用户取消」与
/// 「被新会话顶掉」，从而给出正确文案。
/// [lc-1747] 不再销毁窗（单例常驻）：泊车（隐藏 + about:blank）即可；正在跑的
/// flow 会在下个轮询 tick 看到 cancel 标志自行收尾。
pub(super) fn cancel_captcha(app: &AppHandle, reason: u8) {
    let label = {
        let Ok(mut g) = captcha_session().lock() else {
            return;
        };
        match g.take() {
            Some(h) => {
                h.cancel.store(reason, Ordering::Relaxed);
                h.label
            }
            None => return,
        }
    };
    park_webview(app, &label);
}

/// 收尾：收割 HTML + UA + cookie 存入内存 jar（对齐 Kazumi `_saveCookiesAndUnload`）。
/// [lc-1747] 收割页复用（对齐 Kazumi tryParseHarvestedSearch）：验证页 URL =
/// searchURL 替换 @keyword，验证通过后的 outerHTML 多半**就是**那次搜索的结果页 ——
/// 直接按规则的搜索 XPath 解析，解析出结果就写入一次性缓存（set_harvest_cache），
/// 前端 verified 事件后的自动重搜直接命中（via:"harvest"）；解析为空（仍是挑战页 /
/// 跳转中转页）不缓存，照旧走网络。api 模式的搜索页是 JSON 接口，HTML 复用无意义，跳过。
pub(super) async fn harvest_captcha(
    app: &AppHandle,
    rule: &Rule,
    keyword: &str,
    label: &str,
    page_url: &str,
) {
    let Some(w) = app.get_webview_window(label) else {
        return;
    };
    let html = eval_json(
        &w,
        "document.documentElement ? document.documentElement.outerHTML : ''",
    )
    .await
    .and_then(|s| serde_json::from_str::<String>(&s).ok())
    .unwrap_or_default();
    let ua = eval_json(&w, "navigator.userAgent || ''")
        .await
        .and_then(|s| serde_json::from_str::<String>(&s).ok())
        .unwrap_or_default();
    let mut cookies: Vec<(String, String)> = Vec::new();
    if let Ok(u) = Url::parse(page_url) {
        if let Ok(cs) = w.cookies_for_url(u) {
            for c in cs {
                cookies.push((c.name().to_string(), c.value().to_string()));
            }
        }
    }
    crate::libmpv::trace(&format!(
        "[webrs] 验证收尾: html {} 字节, cookie {} 条",
        html.len(),
        cookies.len()
    ));
    save_cookies(&rule.name, cookies, Some(ua));
    if !html.is_empty() && !keyword.is_empty() && rule.search_mode != "api" {
        match parse_search_items(rule, &html) {
            Ok(items) if !items.is_empty() => {
                crate::libmpv::trace(&format!(
                    "[webrs] 收割页复用: {} · {} 解析出 {} 条搜索结果，已写入缓存",
                    rule.name,
                    keyword,
                    items.len()
                ));
                set_harvest_cache(&rule.name, keyword, items);
            }
            _ => {}
        }
    }
}

/// 轮询验证页状态直到通过/失败/超时，然后统一收尾（[lc-1747] 泊车窗，不销毁）。
pub(super) async fn run_captcha_flow(
    app: AppHandle,
    rule: Rule,
    label: String,
    initial_url: String,
    keyword: String,
    cancel: Arc<AtomicU8>,
) {
    let cfg = rule.anti_crawler_config.clone();
    let name = rule.name.clone();
    let _ = app.emit(
        "webrs-captcha-status",
        json!({ "rule": name, "status": "loading", "error": "" }),
    );

    let deadline = std::time::Instant::now() + std::time::Duration::from_secs(90);
    let mut last_image = String::new();
    let mut saw_action = false;
    // [lc-1747] 补注/坏窗计数：验证脚本不进 initialization_script（按规则不同），
    // 导航后的新文档里 window.__aniboxCaptcha 为 null —— 发现缺失就 eval 注入一次
    // （幂等，脚本自带 if (window.__aniboxCaptcha) return），SPA / 慢加载页面
    // load 前后都能覆盖。eval 通道持续失败则判坏窗（下次任务自动重建）。
    let mut inject_misses = 0u32;
    let mut eval_fail_streak = 0u32;
    let outcome: Result<(), String> = loop {
        // [lc-1624] 取消原因分型：被新会话顶掉 ≠ 用户取消 ≠ 失败
        let cancel_reason = cancel.load(Ordering::Relaxed);
        if cancel_reason != CAPTCHA_CANCEL_NONE {
            break Err(if cancel_reason == CAPTCHA_CANCEL_SUPERSEDED {
                "已被新的验证会话取代".to_string()
            } else {
                "已取消".to_string()
            });
        }
        if std::time::Instant::now() > deadline {
            break Err("验证超时，请重试".into());
        }
        tokio::time::sleep(std::time::Duration::from_millis(350)).await;
        let Some(w) = app.get_webview_window(&label) else {
            break Err("验证窗口已关闭".into());
        };
        let raw = match eval_json(&w, "window.__aniboxCaptcha || null").await {
            Some(v) => v,
            None => {
                // eval 调用本身失败（窗死 / 超时）：计坏窗，连续 60 次（≈21s）判死
                eval_fail_streak += 1;
                if eval_fail_streak >= 60 {
                    break Err("验证窗无响应（WebView 可能已崩溃），请重试".into());
                }
                continue;
            }
        };
        eval_fail_streak = 0;
        let Ok(v) = serde_json::from_str::<Value>(&raw) else {
            continue;
        };
        // [lc-1747] 补注：新文档尚未注入（导航后 / SPA 路由切换）→ eval 注入后下轮再看
        if v.is_null() {
            inject_misses += 1;
            let _ = w.eval(captcha_script(&cfg));
            if inject_misses >= 100 {
                break Err("验证脚本注入不生效（页面持续导航或 WebView 异常），请重试".into());
            }
            continue;
        }
        inject_misses = 0;
        let status = v.get("status").and_then(|s| s.as_str()).unwrap_or("");
        let image = v.get("image").and_then(|s| s.as_str()).unwrap_or("");
        let url = v.get("url").and_then(|s| s.as_str()).unwrap_or("");
        // type1：新验证码图 → 推给前端弹窗
        if cfg.captcha_type == 1 && !image.is_empty() && image != last_image {
            last_image = image.to_string();
            let _ = app.emit("webrs-captcha", json!({ "rule": name, "image": image }));
        }
        if status == "clicked" || status == "submitted" {
            saw_action = true;
        }
        if status == "done" {
            break Ok(());
        }
        if status == "fail" {
            let log = v
                .get("log")
                .and_then(|s| s.as_str())
                .filter(|s| !s.is_empty())
                .unwrap_or("验证脚本执行失败");
            break Err(log.to_string());
        }
        // 导航视为成功：仅当已发生交互（点击/提交）后，避免 http→https 之类的自动跳转误判
        if saw_action && !url.is_empty() && url != initial_url {
            break Ok(());
        }
    };

    if outcome.is_ok() {
        harvest_captcha(&app, &rule, &keyword, &label, &initial_url).await;
    }
    // [lc-1747] 泊车（隐藏 + about:blank 释放页面资源），窗保留给下次验证复用
    park_webview(&app, &label);
    // 清会话（仅当仍是本会话，避免误清新会话）
    if let Ok(mut g) = captcha_session().lock() {
        if g.as_ref().map(|h| h.label.as_str()) == Some(label.as_str()) {
            *g = None;
        }
    }
    match outcome {
        Ok(()) => {
            crate::libmpv::trace(&format!("[webrs] 反爬验证通过: {name}"));
            let _ = app.emit(
                "webrs-captcha-status",
                json!({ "rule": name, "status": "verified", "error": "" }),
            );
        }
        Err(e) => {
            // [lc-1624] 取消 / 被顶掉 **不是**验证失败：发 cancelled 状态，
            // 前端据此清态（不弹"验证失败"），避免误报「失败 · dalvdm：已取消」。
            let cancel_reason = cancel.load(Ordering::Relaxed);
            if cancel_reason != CAPTCHA_CANCEL_NONE {
                crate::libmpv::trace(&format!("[webrs] 反爬验证中止: {name} · {e}"));
                let _ = app.emit(
                    "webrs-captcha-status",
                    json!({ "rule": name, "status": "cancelled", "error": e }),
                );
            } else {
                crate::libmpv::trace(&format!("[webrs] 反爬验证失败: {name} · {e}"));
                let _ = app.emit(
                    "webrs-captcha-status",
                    json!({ "rule": name, "status": "failed", "error": e }),
                );
            }
        }
    }
}

/// [lc-1606] 发起反爬验证：懒创建/复用常驻单例窗（webrs-captcha）加载搜索页，
/// 验证脚本由 flow 导航后 eval 注入 + 轮询补注。
/// 立即返回；结果经 `webrs-captcha`（type1 图）/`webrs-captcha-status` 事件回传。
#[tauri::command]
pub async fn webrs_captcha_start(
    app: AppHandle,
    rule_name: String,
    keyword: String,
) -> Result<(), String> {
    let rules = load_rules(&app).await?;
    let rule = find_rule(&rules, &rule_name)?.clone();
    if !rule.anti_crawler_config.enabled {
        return Err(format!("规则「{}」未启用反爬验证", rule.name));
    }
    if rule.search_url.is_empty() {
        return Err("规则缺少 searchURL".into());
    }
    let encoded = urlencoding::encode(keyword.trim()).to_string();
    let url = rule.search_url.replace("@keyword", &encoded);

    // [lc-1624] 串行化整个「发起验证」：保证同一时刻只有一个会话在建立。
    // 持锁到会话登记完成为止。
    let _start_guard = captcha_start_lock().lock().await;

    // 撤掉可能存在的旧会话 —— 用 SUPERSEDED 原因，让它给"被取代"文案而不是"验证失败"
    cancel_captcha(&app, CAPTCHA_CANCEL_SUPERSEDED);
    let cancel = Arc::new(AtomicU8::new(CAPTCHA_CANCEL_NONE));

    // 验证页 URL 无效则直接失败，不必动窗
    let target = Url::parse(&url).map_err(|_| format!("验证页 URL 无效: {url}"))?;

    // 建窗闭包（仅首次建窗 / 窗死亡重建时调用）：
    // · **不设** initialization_script —— 验证脚本按规则配置不同（IMG/INPUT/BTN/TYPE），
    //   单例窗一次性绑定切不了任务；改为 flow 里导航后 eval 注入 + 轮询补注。
    // · 窗 UA 恒定 WEBVIEW_UA（clearance cookie 与签发 UA 绑定，收割闭环天然一致）。
    // · [lc-1613] 必须与主窗口传**完全相同**的 additionalBrowserArgs（0x8007139F 对齐）。
    let target_make = target.clone();
    let make = move |app: &AppHandle, label: &str| {
        let mut b = tauri::webview::WebviewWindowBuilder::new(
            app,
            label,
            tauri::WebviewUrl::External(target_make.clone()),
        )
        .title("AniBox 人机验证")
        .visible(false)
        .inner_size(480.0, 600.0)
        .center()
        .user_agent(WEBVIEW_UA);
        if let Some(args) = main_window_browser_args(app) {
            b = b.additional_browser_args(&args);
        }
        b.build().map(|_| ())
    };

    let (label, created) = match ensure_persistent(&app, CAPTCHA_LABEL, make).await {
        Ok(v) => v,
        Err(e) => return Err(format!("创建验证窗口失败: {e}")),
    };
    // 复用路径：单例窗导航到本任务验证页（确保隐藏；上个会话可能刚手动验证过）
    if !created {
        let w = app
            .get_webview_window(&label)
            .ok_or("验证窗口不可用，请重试")?;
        w.navigate(target)
            .map_err(|e| format!("验证窗口导航失败: {e}"))?;
        let _ = w.hide();
    }

    // 建窗成功后才登记会话（label 可能因重试变成 `-r1`，提交/取消都按它找窗）
    {
        let mut g = captcha_session().lock().map_err(|e| e.to_string())?;
        *g = Some(CaptchaHandle {
            rule: rule.name.clone(),
            label: label.clone(),
            cancel: cancel.clone(),
        });
    }

    let app3 = app.clone();
    tauri::async_runtime::spawn(async move {
        run_captcha_flow(app3, rule, label, url, keyword, cancel).await;
    });
    Ok(())
}

/// [lc-1606] type1：前端把用户输入的验证码交回来，在窗里回填并点提交。
#[tauri::command]
pub async fn webrs_captcha_submit(
    app: AppHandle,
    rule_name: String,
    code: String,
) -> Result<(), String> {
    let rules = load_rules(&app).await?;
    let rule = find_rule(&rules, &rule_name)?.clone();
    let code = code.trim().to_string();
    if code.is_empty() {
        return Err("验证码为空".into());
    }
    let label = {
        let g = captcha_session().lock().map_err(|e| e.to_string())?;
        match g.as_ref() {
            Some(h) if h.rule.eq_ignore_ascii_case(&rule_name) => h.label.clone(),
            _ => return Err("没有进行中的验证会话，请重新发起".into()),
        }
    };
    let w = app
        .get_webview_window(&label)
        .ok_or("验证窗口已关闭，请重新发起验证")?;
    let script = captcha_submit_script(&rule.anti_crawler_config, &code);
    w.eval(script)
        .map_err(|e| format!("提交验证码失败: {e}"))?;
    Ok(())
}

/// [lc-1606] 用户取消验证：撤销会话并泊车窗口（[lc-1747] 单例不销毁）。
/// [lc-1624] 用 USER 原因 —— 正在跑的 flow 会发 `cancelled` 状态（而非 `failed`），
/// 前端据此清态，不再误报「人机验证失败 · …：已取消」。
#[tauri::command]
pub async fn webrs_captcha_cancel(app: AppHandle) -> Result<(), String> {
    cancel_captcha(&app, CAPTCHA_CANCEL_USER);
    Ok(())
}

/// [lc-1747] 可见窗手动验证兜底：把 `webrs-captcha` 常驻单例窗显示出来
/// （480x600、居中、置前）加载 `url`，用户在**真实可见的网页**里手动完成任意验证
/// （复杂 Cloudflare 交互挑战这类隐藏窗自动验证兜不住的场景）。
/// Rust 侧继续轮询判定「验证完成」（见 run_visible_captcha_flow），过完收割
/// cookie+UA（复用现有收割逻辑）、重新隐藏、泊车，并发 `webrs-captcha-status`
/// （status:"verified"）——前端与自动验证同一通道。
/// 命令本身发起即返回（Ok），结果全走事件。
#[tauri::command]
pub async fn webrs_captcha_visible(
    app: AppHandle,
    rule_name: String,
    url: String,
) -> Result<(), String> {
    let rules = load_rules(&app).await?;
    let rule = find_rule(&rules, &rule_name)?.clone();
    let url = url.trim().to_string();
    if url.is_empty() {
        return Err("URL 为空".into());
    }
    let target = Url::parse(&url).map_err(|_| format!("验证页 URL 无效: {url}"))?;

    let _start_guard = captcha_start_lock().lock().await;
    // 与自动验证共用单例窗：顶掉旧会话（同一时刻只有一个验证会话）
    cancel_captcha(&app, CAPTCHA_CANCEL_SUPERSEDED);
    let cancel = Arc::new(AtomicU8::new(CAPTCHA_CANCEL_NONE));

    // 建窗闭包与 webrs_captcha_start 一致（隐藏建、导航后展示；不设验证脚本）
    let target_make = target.clone();
    let make = move |app: &AppHandle, label: &str| {
        let mut b = tauri::webview::WebviewWindowBuilder::new(
            app,
            label,
            tauri::WebviewUrl::External(target_make.clone()),
        )
        .title("AniBox 人机验证（手动）")
        .visible(false)
        .inner_size(480.0, 600.0)
        .center()
        .user_agent(WEBVIEW_UA);
        if let Some(args) = main_window_browser_args(app) {
            b = b.additional_browser_args(&args);
        }
        b.build().map(|_| ())
    };

    let (label, created) = match ensure_persistent(&app, CAPTCHA_LABEL, make).await {
        Ok(v) => v,
        Err(e) => return Err(format!("创建验证窗口失败: {e}")),
    };
    let w = app
        .get_webview_window(&label)
        .ok_or("验证窗口不可用，请重试")?;
    if !created {
        w.navigate(target)
            .map_err(|e| format!("验证窗口导航失败: {e}"))?;
    }
    // 展示：尺寸/位置归位（上个会话可能动过）+ 居中 + 置前
    let _ = w.set_size(tauri::LogicalSize::new(480.0, 600.0));
    let _ = w.center();
    let _ = w.show();
    let _ = w.set_focus();

    {
        let mut g = captcha_session().lock().map_err(|e| e.to_string())?;
        *g = Some(CaptchaHandle {
            rule: rule.name.clone(),
            label: label.clone(),
            cancel: cancel.clone(),
        });
    }

    let app3 = app.clone();
    tauri::async_runtime::spawn(async move {
        run_visible_captcha_flow(app3, rule, label, url, cancel).await;
    });
    Ok(())
}

/// [lc-1747] 可见窗验证轮询。完成判定信号（满足其一即算过）：
/// ① 反爬检测器由**命中转不命中**（`saw_challenge && !challenge_now` —— SPA 内完成
///    验证、URL 不变的形态）；
/// ② 已**导航离开**初始挑战页且当前页不再命中检测器（`url != initial_url`）。
/// 起步 3s 保护（页面没加载起来前空白 / 旧文档不参与判定）；outerHTML 检测降频到
/// 2s 一次（eval 回传大页面有开销），URL 检查每 500ms。
/// 180s 无完成信号只记一条日志、**继续等**（窗口保持打开，用户可能还在操作），
/// 不算失败；用户直接关窗视为取消。
pub(super) async fn run_visible_captcha_flow(
    app: AppHandle,
    rule: Rule,
    label: String,
    initial_url: String,
    cancel: Arc<AtomicU8>,
) {
    let cfg = rule.anti_crawler_config.clone();
    let name = rule.name.clone();
    let _ = app.emit(
        "webrs-captcha-status",
        json!({ "rule": name, "status": "loading", "error": "" }),
    );

    let start = std::time::Instant::now();
    let mut saw_challenge = false;
    let mut last_check = std::time::Instant::now();
    let mut noop_logged = false;
    let outcome: Result<(), String> = loop {
        let cancel_reason = cancel.load(Ordering::Relaxed);
        if cancel_reason != CAPTCHA_CANCEL_NONE {
            break Err(if cancel_reason == CAPTCHA_CANCEL_SUPERSEDED {
                "已被新的验证会话取代".to_string()
            } else {
                "已取消".to_string()
            });
        }
        tokio::time::sleep(std::time::Duration::from_millis(500)).await;
        let Some(w) = app.get_webview_window(&label) else {
            // 用户直接关掉可见窗 = 主动取消（发 cancelled 而非 failed）
            cancel.store(CAPTCHA_CANCEL_USER, Ordering::Relaxed);
            break Err("用户关闭了验证窗口".into());
        };
        // 180s 无动作：仅日志，继续等（用户可能还在操作，窗口保持打开）
        if !noop_logged && start.elapsed() >= std::time::Duration::from_secs(180) {
            noop_logged = true;
            crate::libmpv::trace(&format!(
                "[webrs] 手动验证 {name}: 180s 无完成信号，窗口保持打开继续等待"
            ));
        }
        // 起步保护：页面加载初期（空白 / 旧文档）不参与判定
        if start.elapsed() < std::time::Duration::from_secs(3) {
            continue;
        }
        let state = eval_json(&w, "JSON.stringify({ u: location.href })")
            .await
            .and_then(|s| serde_json::from_str::<Value>(&s).ok());
        let Some(state) = state else { continue };
        let page_url = state.get("u").and_then(|s| s.as_str()).unwrap_or("");
        let left_initial = !page_url.is_empty() && page_url != initial_url;
        // 检测降频（2s 一次）：未到检测窗口的 tick 只更新导航状态，不做完成判定
        // （避免把「还没测」当作「仍挑战/不挑战」，误置 saw_challenge）。
        if last_check.elapsed() < std::time::Duration::from_secs(2) {
            continue;
        }
        last_check = std::time::Instant::now();
        let challenge_now = eval_json(
            &w,
            "document.documentElement ? document.documentElement.outerHTML : ''",
        )
        .await
        .and_then(|s| serde_json::from_str::<String>(&s).ok())
        .map(|html| {
            // webview 内拿不到 cf-mitigated 响应头，只用 xpath/text/regex 检测器
            detects_captcha_challenge(
                &HttpResp {
                    status: reqwest::StatusCode::OK,
                    body: html,
                    cf_mitigated: false,
                },
                &cfg,
            )
        })
        .unwrap_or(false); // 拿不到 HTML：保守视为仍挑战（不触发完成判定）
        if challenge_now {
            saw_challenge = true;
            continue;
        }
        if saw_challenge || left_initial {
            break Ok(());
        }
    };

    if outcome.is_ok() {
        // 手动验证入口没有关键词（keyword 留空 → 不写搜索缓存，只收 cookie+UA）
        harvest_captcha(&app, &rule, "", &label, &initial_url).await;
    }
    park_webview(&app, &label);
    if let Ok(mut g) = captcha_session().lock() {
        if g.as_ref().map(|h| h.label.as_str()) == Some(label.as_str()) {
            *g = None;
        }
    }
    match outcome {
        Ok(()) => {
            crate::libmpv::trace(&format!("[webrs] 手动验证通过: {name}"));
            let _ = app.emit(
                "webrs-captcha-status",
                json!({ "rule": name, "status": "verified", "error": "" }),
            );
        }
        Err(e) => {
            let cancel_reason = cancel.load(Ordering::Relaxed);
            if cancel_reason != CAPTCHA_CANCEL_NONE {
                crate::libmpv::trace(&format!("[webrs] 手动验证中止: {name} · {e}"));
                let _ = app.emit(
                    "webrs-captcha-status",
                    json!({ "rule": name, "status": "cancelled", "error": e }),
                );
            } else {
                crate::libmpv::trace(&format!("[webrs] 手动验证失败: {name} · {e}"));
                let _ = app.emit(
                    "webrs-captcha-status",
                    json!({ "rule": name, "status": "failed", "error": e }),
                );
            }
        }
    }
}

// ───────────────────────── mpv 播放 ─────────────────────────

/// [lc-1500] 在线资源直链 → 独立 mpv。m3u8 直链普遍校验 Referer/UA，
/// 通过 mpv 的 `referrer` / `user-agent` 属性带上（HLS 分段请求沿用）。
#[tauri::command]
pub async fn webrs_play(
    state: State<'_, crate::AppState>,
    app: AppHandle,
    url: String,
    referer: Option<String>,
    ua: Option<String>,
    // [lc-1615] 观影记录元数据（可选；老调用方不传时仅按直链 URL 记一笔，不影响播放）。
    // title = 番剧名、episode = 集名、rule_name = 规则源名、episode_url = 集页面 URL（去重键）。
    title: Option<String>,
    episode: Option<String>,
    rule_name: Option<String>,
    episode_url: Option<String>,
    // [lc-1769] 详情页竖版海报（完整代理 URL）——观影记录在线源条目的封面来源
    poster: Option<String>,
) -> Result<(), String> {
    let cfg = state.config.read().await.clone();
    // 播放器可用性前置校验（mpv 路径非空 / PotPlayer 路径有效）
    let _ = crate::player::resolve_player(&cfg)?;
    // [lc-1618] 埋点：入口留痕（含直链与是否带 Referer/UA），便于把「播不了」定位到
    // 「预检没过 / 会话没起 / loadfile 失败 / 加载后源站拒流」中的哪一步。
    crate::libmpv::trace(&format!(
        "[webrs] play: 收到播放请求 url={url} referer={:?} ua={:?} poster_len={}",
        referer.as_deref().filter(|s| !s.is_empty()),
        ua.as_deref().filter(|s| !s.is_empty()),
        poster.as_deref().map(|p| p.len()).unwrap_or(0)
    ));

    // 直链预检（带 Referer/UA；只看状态码，不读 body）
    // [lc-1748] 预检降级为「留痕不拦截」：reqwest 的指纹（TLS / 头序）与 mpv/ffmpeg
    // 完全不同，部分 CDN/WAF 对非浏览器指纹直接 403/404 —— 真机能播的直链被预检
    // 误杀（用户实测「同源 Kazumi 能播、AniBox 显示 404」的主路径之一；Kazumi
    // 从不做预检，直链直接交 media_kit）。真正的失败由 mpv 的 end-file(error)
    // 报告（mpv.rs 会 emit mpv-end + OSD），前端已有兜底显示，不丢诊断。
    {
        let client = http()?;
        let mut req = client
            .get(&url)
            .header("user-agent", ua.clone().unwrap_or_else(random_ua));
        if let Some(r) = &referer {
            if !r.is_empty() {
                req = req.header("referer", r);
            }
        }
        match req.send().await {
            Ok(resp) => {
                let status = resp.status();
                if status.is_success() || status == reqwest::StatusCode::PARTIAL_CONTENT {
                    crate::libmpv::trace(&format!("[webrs] 直链预检 ok: {status} {url}"));
                } else {
                    crate::libmpv::trace(&format!(
                        "[webrs] play: 直链预检返回 {status}（reqwest 指纹可能被 CDN 拒，不拦截，交给 mpv 实播验证）"
                    ));
                }
            }
            Err(e) => {
                crate::libmpv::trace(&format!("[webrs] play: 直链预检请求失败: {e}（不拦截，交给 mpv）"));
            }
        }
    }

    // [player] 统一入口：
    //   · mpv：新建会话时 URL+Referer/UA 全部进命令行（零启动期 IPC）；复用会话走 IPC。
    //   · PotPlayer：命令行不支持 Referer/UA → player 内部注册到本地 relay（22349）再播放；
    //     relay URL 路径附带「番名 - 集名」，PotPlayer 标题/播放列表项显示可读中文名。
    // [lc-1615] 拼一个可读标题供播放器显示（历史记录仍用 title/episode 原字段）。
    // [title] 在线源的番名/集名也可能是繁体：展示层统一转简体，匹配/历史仍用原值。
    let display_title = {
        let t = title.as_deref().map(str::trim).filter(|s| !s.is_empty());
        let e = episode.as_deref().map(str::trim).filter(|s| !s.is_empty());
        let raw = match (t, e) {
            (Some(t), Some(e)) => format!("{t} - {e}"),
            (Some(t), None) => t.to_string(),
            (None, Some(e)) => e.to_string(),
            (None, None) => String::new(),
        };
        crate::zh::to_simplified(&raw)
    };
    let headers = crate::player::HttpHeaders::new(referer.clone(), ua.clone());
    let header_ref = if headers.needs_relay() { Some(&headers) } else { None };
    // [progress] 在线源没有飞牛 item：清空退出兜底跟踪器，避免 mpv 复用会话时
    // 把上一部库内作品的进度误回传到飞牛「继续观看」。
    crate::fnos_progress::begin("", "");
    let launch_res = crate::player::launch(
        &app,
        &state,
        &cfg,
        &url,
        &display_title,
        0.0,
        0.0,
        header_ref,
        &[],
        None,
        false,
    )
    .await;
    crate::libmpv::trace("[webrs] play: player::launch 完成");

    // [lc-1615] 起播成功 → 落一笔本机播放历史（观影记录页数据源）。
    // [lc-1710] 先记录、后传播播放器错误：只要已把可播地址交给播放器就算一次观看，
    // 不能因 IPC/启动失败丢掉记录。去重由 history 内部按剧级 series_key（在线源 = 番剧名）。
    let key = episode_url.filter(|s| !s.is_empty()).unwrap_or_else(|| url.clone());
    crate::history::record(
        &app,
        crate::history::WatchRecord {
            guid: format!("webrs:{}", key),
            title: title.unwrap_or_default(),
            episode: episode.unwrap_or_default(),
            poster: poster.clone().unwrap_or_default(),
            tmdb_id: String::new(),
            bgm_id: String::new(),
            media_type: "webrs".into(),
            played_at: crate::history::now_ms(),
            source: "webrs".into(),
            source_name: rule_name.unwrap_or_default(),
            parent_guid: String::new(),
            // [lc-1631] 在线源起播时拿不到总时长/进度 → 如实留空；
            // 实际观看时长由前端会话计时在播放结束回填（record_watch_session）。
            duration_ms: 0,
            watched_ms: 0,
            progress: 0.0,
            finished: false,
            ..Default::default()
        },
    );
    launch_res?;
    Ok(())
}

