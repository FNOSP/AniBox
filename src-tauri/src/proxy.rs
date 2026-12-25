//! Go 代理守护：对齐 Fntv-Plus `src/main/common/proxy.ts` 的关键行为 ——
//! 先探测 127.0.0.1:22346 是否已在监听（复用已运行实例），否则 spawn proxy.exe 并轮询端口就绪。

use serde_json::Value;
use std::sync::atomic::{AtomicU16, Ordering};
use std::sync::OnceLock;

pub const PROXY_PORT: u16 = 22346;
const PROXY_FALLBACK_PORT: u16 = 22348;
const EXPECTED_PROXY_VER: &str = "20261221-quark-v6";

static ACTIVE_PROXY_PORT: AtomicU16 = AtomicU16::new(PROXY_PORT);

/// 复用本地 Go 代理探测与播放控制连接池，避免每次起播/健康检查重建客户端。
pub(crate) fn shared_client() -> Result<&'static reqwest::Client, String> {
    static C: OnceLock<reqwest::Client> = OnceLock::new();
    if let Some(c) = C.get() {
        return Ok(c);
    }
    let built = reqwest::Client::builder()
        .no_proxy()
        .pool_idle_timeout(std::time::Duration::from_secs(60))
        .build()
        .map_err(|e| format!("构建代理客户端失败: {e}"))?;
    let _ = C.set(built);
    C.get().ok_or_else(|| "代理客户端未初始化".to_string())
}

pub fn active_port() -> u16 {
    ACTIVE_PROXY_PORT.load(Ordering::Relaxed)
}

fn port_ready(port: u16) -> bool {
    std::net::TcpStream::connect(("127.0.0.1", port)).is_ok()
}

async fn is_expected_proxy(port: u16) -> bool {
    if !port_ready(port) {
        return false;
    }
    let Ok(client) = shared_client() else {
        return false;
    };
    let url = format!("http://127.0.0.1:{port}/api/v1/health");
    let Ok(resp) = client
        .get(&url)
        .timeout(std::time::Duration::from_millis(1200))
        .send()
        .await
    else {
        return false;
    };
    if !resp.status().is_success() {
        return false;
    }
    let Ok(val) = resp.json::<Value>().await else {
        return false;
    };
    val.get("ver").and_then(|v| v.as_str()) == Some(EXPECTED_PROXY_VER)
}

/// 就绪则直接返回；若 22346 被旧版残留 proxy.exe 占用，则自动在备用端口 22348 拉起新版 proxy.exe。
pub async fn ensure(
    proxy_path: &str,
    holder: &tokio::sync::Mutex<Option<std::process::Child>>,
) -> Result<(), String> {
    if is_expected_proxy(PROXY_PORT).await {
        ACTIVE_PROXY_PORT.store(PROXY_PORT, Ordering::Relaxed);
        return Ok(());
    }
    if is_expected_proxy(PROXY_FALLBACK_PORT).await {
        ACTIVE_PROXY_PORT.store(PROXY_FALLBACK_PORT, Ordering::Relaxed);
        return Ok(());
    }
    let target_port = if port_ready(PROXY_PORT) {
        crate::libmpv::trace(&format!(
            "[proxy] 127.0.0.1:{PROXY_PORT} 存在旧版代理残留，改在 127.0.0.1:{PROXY_FALLBACK_PORT} 启动新版 proxy"
        ));
        PROXY_FALLBACK_PORT
    } else {
        PROXY_PORT
    };
    if !std::path::Path::new(proxy_path).exists() {
        #[cfg(target_os = "windows")]
        let hint = "third_party/proxy/proxy.exe";
        #[cfg(not(target_os = "windows"))]
        let hint = "third_party/proxy/proxy";
        return Err(format!(
            "Go 代理不存在: {}（可在登录页高级设置里改为安装目录下的 {}）",
            proxy_path, hint
        ));
    }
    // [macos] 打包进 .app 的 proxy 可能丢失可执行位（dmg → 拖进 /Applications 的复制链路
    // 不保证保留 mode）。spawn 前主动补一次 0o755；失败不致命（真没权限时 spawn 会报清晰错误）。
    #[cfg(not(target_os = "windows"))]
    {
        use std::os::unix::fs::PermissionsExt as _;
        if let Ok(meta) = std::fs::metadata(proxy_path) {
            if meta.permissions().mode() & 0o111 == 0 {
                let _ = std::fs::set_permissions(
                    proxy_path,
                    std::fs::Permissions::from_mode(0o755),
                );
            }
        }
    }
    let mut cmd = std::process::Command::new(proxy_path);
    // [perf-mem] 为 Go 代理设置软内存上限（64MiB），促使 GC 及时归还闲置堆内存给 OS
    // 接管 stdout 并由独立线程全速排空，把关键网盘/回退/错误日志并入 anibox.log 便于定位播放故障
    cmd.env("GOMEMLIMIT", "64MiB")
        .env("ANIBOX_PROXY_ADDR", format!("127.0.0.1:{target_port}"))
        .stdout(std::process::Stdio::piped())
        .stderr(std::process::Stdio::null());
    // CREATE_NO_WINDOW 仅 Windows 有；其它平台无需处理。
    #[cfg(target_os = "windows")]
    {
        use std::os::windows::process::CommandExt as _;
        cmd.creation_flags(0x0800_0000);
    }
    let mut child = cmd
        .spawn()
        .map_err(|e| format!("启动 Go 代理失败: {}", e))?;
    if let Some(stdout) = child.stdout.take() {
        std::thread::spawn(move || {
            use std::io::{BufRead as _, BufReader};
            let reader = BufReader::new(stdout);
            for line in reader.lines().map_while(Result::ok) {
                let s = line.trim();
                if s.is_empty() || s.starts_with("[GIN]") {
                    continue;
                }
                if s.contains("[cloud]")
                    || s.contains("[quark-chunk]")
                    || s.contains("云存储")
                    || s.contains("开始代理")
                    || s.contains("重签")
                    || s.contains("回退")
                    || s.contains("响应状态")
                    || s.contains("[WARN]")
                    || s.contains("[ERROR]")
                    || s.contains("失败")
                {
                    crate::libmpv::trace(&format!("[proxy] {s}"));
                }
            }
        });
    }
    let _ = holder.lock().await.insert(child);
    for _ in 0..40 {
        if port_ready(target_port) {
            ACTIVE_PROXY_PORT.store(target_port, Ordering::Relaxed);
            crate::libmpv::trace(&format!(
                "[proxy] 已就绪 127.0.0.1:{target_port} (ver={EXPECTED_PROXY_VER})"
            ));
            return Ok(());
        }
        tokio::time::sleep(std::time::Duration::from_millis(200)).await;
    }
    Err(format!("Go 代理启动超时（127.0.0.1:{target_port} 未监听）"))
}

/// [lc-101] 预检直链：Go 代理解析失败时返回的是 **HTTP 500 + JSON 错误体**
/// （实测日志：`[e][curl] HTTP error 500` + `type=application/json`），而 mpv 侧只会给
/// "Failed to open" 这种笼统错误 —— 用户看到的就是"半天没反应、错误不显示"。
/// 这里先用 reqwest 探一次：非 2xx 直接把代理给的 msg/正文原文抛出来当错误文案；
/// 2xx 则只是读了响应头就丢弃连接（顺带把代理/连接预热了，代价一个网络缓冲）。
pub async fn probe(url: &str) -> Result<(), String> {
    let client = shared_client()?;
    let resp = client
        .get(url)
        .timeout(std::time::Duration::from_secs(20))
        // 只探首字节（206/200 均算成功），避免对 115/网盘额外拉起一条整文件下载连接触发并发风控
        .header("Range", "bytes=0-0")
        .send()
        .await
        .map_err(|e| format!("直链不可达（Go 代理 127.0.0.1:22346 在跑吗？）: {e}"))?;
    let status = resp.status();
    if status.is_success() {
        return Ok(());
    }
    let body = resp.text().await.unwrap_or_default();
    let body_trim: String = body.chars().take(400).collect();
    let msg = serde_json::from_str::<Value>(&body_trim)
        .ok()
        .and_then(|v| {
            ["msg", "message", "error", "err", "data"]
                .iter()
                .find_map(|k| v.get(*k).and_then(|m| m.as_str()).map(|s| s.to_string()))
        })
        .unwrap_or_else(|| body_trim.clone());
    Err(format!("直链返回 {status}：{msg}"))
}

/// JS `escape()` 的等价实现。主仓库 `getProxyUrl` 用的是 `escape(cfg.domain)`（不是
/// `encodeURIComponent`）：不转义 `A-Za-z0-9@*_+-./`，其余转 `%XX` ⇒ domain 里的 `:` `/` 保持原样。
/// 我们原来用 urlencoding 会把 `/` 编成 `%2F`，虽然代理解码后等价，但既然要抄就抄一致。
fn js_escape(s: &str) -> String {
    let mut out = String::with_capacity(s.len() + 8);
    for b in s.bytes() {
        let c = b as char;
        if c.is_ascii_alphanumeric() || matches!(c, '@' | '*' | '_' | '+' | '-' | '.' | '/') {
            out.push(c);
        } else {
            out.push_str(&format!("%{:02X}", b));
        }
    }
    out
}

/// 构造播放直链 URL，逐段对齐 `media.ts:831-842 getProxyUrl`：
/// `token`/`account` 原样插入；`domain` 走 `escape()`；`cookie` 走 `encodeURIComponent` 且仅在非空时追加；
/// `skipVerify` 在 Electron 侧按"可信/私有主机"判定，本 PoC 的 NAS 都是内网地址 ⇒ 恒为 1。
pub fn play_url(cfg: &crate::config::Config, item_guid: &str) -> String {
    let domain = js_escape(cfg.server.trim_end_matches('/'));
    let cookie_raw = format!("Trim-MC-token={}", cfg.token);
    let cookie_param = if cookie_raw.trim().is_empty() {
        String::new()
    } else {
        format!("&cookie={}", urlencoding::encode(&cookie_raw))
    };
    format!(
        "http://127.0.0.1:{}/api/v1/playvideo/{}?token={}&skipVerify=1&account={}&domain={}&useNasLocal={}&sourceIndex=0{}",
        active_port(),
        item_guid,
        cfg.token,
        cfg.username,
        domain,
        if cfg.nas_proxy_enabled { 1 } else { 0 },
        cookie_param
    )
}

/// [lc-2304] 清晰度清单地址（与 `play_url` 同一套参数，路径换成 qualities）。
/// 应用起播后查一次：多档才把档位推给 mpv 底栏按钮，单档不显示（不做假档位）。
pub fn qualities_url(cfg: &crate::config::Config, item_guid: &str) -> String {
    let domain = js_escape(cfg.server.trim_end_matches('/'));
    let cookie_raw = format!("Trim-MC-token={}", cfg.token);
    let cookie_param = if cookie_raw.trim().is_empty() {
        String::new()
    } else {
        format!("&cookie={}", urlencoding::encode(&cookie_raw))
    };
    format!(
        "http://127.0.0.1:{}/api/v1/qualities/{}?token={}&skipVerify=1&account={}&domain={}&useNasLocal={}&sourceIndex=0{}",
        active_port(),
        item_guid,
        cfg.token,
        cfg.username,
        domain,
        if cfg.nas_proxy_enabled { 1 } else { 0 },
        cookie_param
    )
}

#[allow(dead_code)]
fn _unused(_v: &Value) {}

/// [lc-2305] 转码会话创建地址（POST）。代理侧会带着 token/cookie/domain
/// 去调飞牛 `play/play`，返回 HLS 的 `play_link`。
pub fn transcode_url(_cfg: &crate::config::Config) -> String {
    format!("http://127.0.0.1:{}/api/v1/transcode", active_port())
}
