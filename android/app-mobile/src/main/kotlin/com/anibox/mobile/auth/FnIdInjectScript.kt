package com.anibox.mobile.auth

/**
 * FN ID 登录页注入脚本（对齐 src-tauri/src/fnid.rs，并升级 Android 原生 @JavascriptInterface 桥接）：
 * - 优先通过 window.__aniboxBridge.onCode(code, origin) 原生同步回传授权码（不受 Android 明文策略限制、不中断页面）；
 * - 同时保留 https://fnid.anibox/code 伪导航与 /oauth/result?code= URL 兜底；
 * - 支持 /signin 授权页自动点击「授权 / Allow / Authorize」与 fnOS「请输入访问码」网关自动填码。
 */
object FnIdInjectScript {
    const val SIGNAL_HOST = "fnid.anibox"
    const val JS_BRIDGE_NAME = "__aniboxBridge"

    fun build(accessCode: String): String {
        val escapedCode = if (accessCode.isBlank()) {
            "null"
        } else {
            "\"" + accessCode.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        }
        return TEMPLATE
            .replace("__ACCESS_CODE__", escapedCode)
            .replace("__SIGNAL_HOST__", SIGNAL_HOST)
            .replace("__BRIDGE__", JS_BRIDGE_NAME)
    }

    private val TEMPLATE = """
        (function() {
            if (window.__anibox_fnid) return;
            window.__anibox_fnid = true;
            var ACCESS_CODE = __ACCESS_CODE__;
            var SIGNAL = 'https://__SIGNAL_HOST__';

            function emitCode(code, origin) {
                if (!code || window.__anibox_code_sent) return;
                window.__anibox_code_sent = true;
                var o = origin || location.origin || '';
                try {
                    if (window.__BRIDGE__ && typeof window.__BRIDGE__.onCode === 'function') {
                        window.__BRIDGE__.onCode(String(code), String(o));
                        return;
                    }
                } catch (e) {}
                try {
                    var q = new URLSearchParams({ c: String(code), u: String(o) }).toString();
                    location.href = SIGNAL + '/code?' + q;
                } catch (e) {}
            }

            function emitLog(msg) {
                try {
                    if (window.__BRIDGE__ && typeof window.__BRIDGE__.onLog === 'function') {
                        window.__BRIDGE__.onLog(String(msg));
                    }
                } catch (e) {}
            }

            function parseAndEmitCode(t) {
                if (window.__anibox_code_sent) return;
                var code = '';
                try {
                    var j = JSON.parse(t || '{}');
                    if (j && j.data && j.data.code) code = String(j.data.code);
                    else if (j && j.code && typeof j.code === 'string') code = String(j.code);
                } catch (e) {}
                if (!code) {
                    var m = (t || '').match(/"code"\s*:\s*"([^"]+)"/);
                    if (m) code = m[1];
                }
                if (code) {
                    emitCode(code, location.origin);
                }
            }

            // 1) 安装 fetch / XHR Hook 捕获 /oauthapi/authorize 响应中的 code
            (function hook() {
                var of = window.fetch;
                if (of) {
                    window.fetch = function() {
                        var url = '';
                        try { url = (arguments[0] && arguments[0].url) || arguments[0] || ''; } catch (e) {}
                        var p = of.apply(this, arguments);
                        try {
                            if (String(url).indexOf('/oauthapi/authorize') !== -1) {
                                p.then(function(r) {
                                    try { r.clone().text().then(parseAndEmitCode); } catch (e) {}
                                }).catch(function() {});
                            }
                        } catch (e) {}
                        return p;
                    };
                }
                var oo = XMLHttpRequest.prototype.open;
                XMLHttpRequest.prototype.open = function(m, u) {
                    this.addEventListener('load', function() {
                        try {
                            if (String(u).indexOf('/oauthapi/authorize') !== -1) {
                                parseAndEmitCode(this.responseText);
                            }
                        } catch (e) {}
                    });
                    return oo.apply(this, arguments);
                };
                var mq = location.href.match(/[?&]code=([^&]+)/);
                if (mq && location.href.indexOf('/oauth/result') !== -1) {
                    emitCode(decodeURIComponent(mq[1]), location.origin);
                }
            })();

            // 2) 中继子域补写 mode=relay Cookie，保证中继网关转发正常
            try {
                var h = (location.hostname || '').toLowerCase();
                if (h.slice(-9) === '.fnos.net') {
                    document.cookie = 'mode=relay; path=/';
                }
            } catch (e) {}

            // 2b) 手机竖屏（< 720px）下 fnOS /signin 桌面版 SPA 会因窄视口溢出或隐藏登录卡片，
            //     强制改写 viewport 为 960px 桌面宽度并等比缩放至手机屏幕可见（与平板横屏一致）
            (function enforceDesktopViewportOnPhone() {
                try {
                    var sw = Math.min(window.screen && window.screen.width ? window.screen.width : 390, window.innerWidth || 390);
                    if (sw < 720) {
                        var targetW = 960;
                        var scale = Math.max(0.32, Math.min(1, sw / targetW)).toFixed(3);
                        var meta = document.querySelector('meta[name="viewport"]');
                        if (!meta && document.head) {
                            meta = document.createElement('meta');
                            meta.setAttribute('name', 'viewport');
                            document.head.appendChild(meta);
                        }
                        if (meta) {
                            meta.setAttribute(
                                'content',
                                'width=' + targetW + ', initial-scale=' + scale + ', minimum-scale=0.25, maximum-scale=2.5, user-scalable=yes'
                            );
                            emitLog('phone viewport adapted: sw=' + sw + ' scale=' + scale);
                        }
                    }
                } catch (e) {}
            })();

            // 3) /signin 授权页自动点击「授权 / Allow / Authorize」
            (function autoSign() {
                if (location.href.indexOf('/signin') === -1) return;
                emitLog('enter /signin page: ' + location.href);
                var n = 0;
                var timer = setInterval(function() {
                    if (window.__anibox_code_sent || ++n > 50) { clearInterval(timer); return; }
                    var els = document.querySelectorAll('button, [role="button"], .submit, [class*="confirm"], [class*="authorize"]');
                    for (var i = 0; i < els.length; i++) {
                        var el = els[i];
                        if (el.disabled) continue;
                        var txt = ((el.innerText || el.textContent || '') + '').trim();
                        if (txt.indexOf('授权') !== -1 || /^(Allow|Authorize)$/i.test(txt)) {
                            emitLog('auto click authorize button: ' + txt);
                            el.click();
                            clearInterval(timer);
                            return;
                        }
                    }
                }, 300);
            })();

            // 4) fnOS「请输入访问码」网关页自动填码提交
            (function fillAccessCode() {
                if (!ACCESS_CODE) return;
                var n = 0;
                var timer = setInterval(function() {
                    if (++n > 15) { clearInterval(timer); return; }
                    var input = document.querySelector('#access-code-input, input[name="access-code"]');
                    var form = input ? input.closest('form') : null;
                    var title = document.querySelector('#page-title');
                    if (!input || !form || !title || title.textContent.trim() !== '请输入访问码') return;
                    clearInterval(timer);
                    emitLog('auto fill access code');
                    var setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set;
                    setter.call(input, ACCESS_CODE);
                    input.dispatchEvent(new Event('input', { bubbles: true }));
                    input.dispatchEvent(new Event('change', { bubbles: true }));
                    setTimeout(function() {
                        if (typeof form.requestSubmit === 'function') form.requestSubmit();
                        else {
                            var s = form.querySelector('button[type="submit"], input[type="submit"]');
                            if (s) s.click();
                        }
                    }, 120);
                }, 400);
            })();
        })();
    """.trimIndent()
}
