//! fntvimg 自定义协议：带会话鉴权代理 NAS 图片 + **TMDB / Bangumi 图片的落盘缓存代理**。
//!
//! Windows 形态：`http://fntvimg.localhost/<path>`；mac 形态：`fntvimg://localhost/<path>`。
//! 路径前缀决定上游：
//!   · `/__tmdb/<rest>`  → `https://tmdb.690075.xyz/img/<rest>`（TMDB 图片域，**免签名**）
//!   · `/__bgm/<rest>`   → 自建镜像 `https://bgm.690075.xyz/img/<rest>`（**签名轨**，与 API 同密钥；
//!     [lc-1569] lain.bgm.tv 客户端侧被 DNS 污染直连必超时 —— 无密钥时才退回直连。明文 http 由前端升 https）
//!   · 其余              → NAS `…/v/api/v1/sys/img<path>`（需会话鉴权，见下）
//! （前缀刻意用 `__tmdb` / `__bgm`：URL 路径里没有需要转义的字符，且 NAS 的图片相对路径
//!   形如 `/f5/04/xxx.webp`，不可能撞上这两个前缀。）
//!
//! 为什么必须走代理（NAS 图片）：WebView 里 <img> 直连 NAS 时是 tauri:// 源，**不带 fnOS 会话 Cookie**，
//! 而 /v/api/v1/sys/img 需要鉴权（浏览器里靠同源 Cookie）→ 图片全裂。
//! 另一个坑：fnOS 80 端口会把 /v/api/v1/* 302 到实际端口，**跨 host 重定向会剥鉴权头**，
//! 所以这里禁止自动重定向、手动带 Cookie 跟随；未鉴权时 NAS 会返回 200+JSON，识别后按 404 处理。
//!
//! 三级缓存（内存 → 磁盘 → 网络）在 crate::disk_cache：命中本地直接返回、**绝不重复请求**
//! （用户要求「拉了就本地缓存不要多拉」），落盘在应用数据目录（不是会被系统清理的 %TEMP%）；
//! 上限/占用/清理见设置面板（lib.rs 的 cache_* 命令）。

use std::sync::OnceLock;
use tauri::http::{Request, Response};
use tauri::{AppHandle, Manager};

use crate::disk_cache;
use crate::AppState;

/// TMDB 图片域（镜像反代 image.tmdb.org；签名轨，与 API 同密钥 `FNTV_TMDB_SECRET`）
/// [lc-2418] pub：detail_artwork_cmd 拼「图片偏好」的下载地址时复用同一个基址
pub const TMDB_IMG_BASE: &str = "https://tmdb.690075.xyz";
/// TMDB 图片官方直连域（无 `FNTV_TMDB_SECRET` 时强制直连官网，不走自建镜像）
pub const TMDB_IMG_DIRECT: &str = "https://image.tmdb.org";
/// Bangumi 图片域（直连 —— 仅作无密钥时的退路；[lc-1569] 客户端侧已被 DNS 污染，正常走镜像）
const BGM_IMG_BASE: &str = "https://lain.bgm.tv";
/// [lc-1569] BGM 图片镜像（自建，签名轨）：`/img/*` → lain.bgm.tv，边缘缓存 30 天
const BGM_MIRROR_BASE: &str = "https://bgm.690075.xyz";
/// Pixiv 图片镜像（自建，签名轨，复用 `FNTV_BGM_SECRET`）
const PIXIV_MIRROR_BASE: &str = "https://pixiv.690075.xyz";
/// Pixiv 官方图片域（无密钥时直连官网并补官方 Referer）
const PIXIV_IMG_DIRECT: &str = "https://i.pximg.net";
/// [lc-2442] 社区图公开域（anibox-public 自定义域；c/=full t/=thumb，30 天生命周期）
const CM_IMG_BASE: &str = "https://img.690075.xyz";

/// NAS 图片代理缩放档位约束：缺省 500（卡片/缩略图），显式 `?w=` 夹紧到 100..=3840。
const NAS_DEFAULT_WIDTH: u32 = 500;
const NAS_MIN_WIDTH: u32 = 100;
const NAS_MAX_WIDTH: u32 = 3840;

/// 解析请求 URI query 中的 `w=<u32>` 宽度参数；缺失或非法时回落默认 500，有效值夹紧到 100..=3840。
fn parse_nas_width(query: Option<&str>) -> u32 {
    query
        .and_then(|q| {
            q.split('&')
                .find_map(|kv| kv.strip_prefix("w="))
                .and_then(|v| v.parse::<u32>().ok())
        })
        .map(|w| w.clamp(NAS_MIN_WIDTH, NAS_MAX_WIDTH))
        .unwrap_or(NAS_DEFAULT_WIDTH)
}

/// 构造 NAS 图片磁盘缓存键：默认档（500）沿用历史键 `img:nas:{path}`，避免老用户既有海报缓存全量失效；
/// 非默认档（如满屏 hero / 详情头图 `?w=1920`）追加 `?w={want_w}` 隔离存储，不同档位互不串图。
fn nas_cache_key(nas_path: &str, want_w: u32) -> String {
    if want_w == NAS_DEFAULT_WIDTH {
        format!("img:nas:{nas_path}")
    } else {
        format!("img:nas:{nas_path}?w={want_w}")
    }
}

fn http_client() -> &'static reqwest::Client {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .danger_accept_invalid_certs(true)
            .redirect(reqwest::redirect::Policy::none())
            .timeout(std::time::Duration::from_secs(20))
            .build()
            .expect("img client build")
    })
}

/// 无鉴权的图片上游（TMDB 镜像 / lain.bgm.tv）：允许自动重定向（图片 CDN 常见 302）。
fn public_client() -> &'static reqwest::Client {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .user_agent("AniBox/0.1 (+https://github.com/YDMY007/Fntv-Plus)")
            .connect_timeout(std::time::Duration::from_secs(6))
            .timeout(std::time::Duration::from_secs(20))
            .build()
            .expect("img public client build")
    })
}

/// [lc-114] 图片并发闸门：首页一次会打出**几百张**海报请求，全部经本代理转发上游。
/// 不限并发时 NAS/网关会被压出 200+HTML 的错误页（表现为图片全挂、变慢，还把并发中的
/// 媒体库 API 挤成"非 JSON"）。这里限制同时在飞的请求数，超出的排队。
fn img_gate() -> &'static tokio::sync::Semaphore {
    static G: OnceLock<tokio::sync::Semaphore> = OnceLock::new();
    G.get_or_init(|| tokio::sync::Semaphore::new(6))
}

/// 上游目标：解析路径前缀 → 缓存键 + 上游 URL（未登录也不需要知道 server/token 的走这里）
enum Target {
    /// NAS 相对路径（原样透传给 /v/api/v1/sys/img）
    Nas(String),
    /// 免鉴权图片上游（TMDB 镜像 / Bangumi）
    Public { key: String, url: String },
    /// [library-cover] 本机自定义封面副本（app_data_dir/library-covers/<文件名>）
    Local(String),
    /// [lc-2354] 画廊本地图片：任意绝对路径（由 gallery.rs::read_local_image 校验并读取）
    Gallery(String),
    /// [lc-2614] Emby / Jellyfin 的图片：需要带 token 抓取，由本模块代发
    Emby {
        key: String,
        account_id: String,
        item_id: String,
        /// `Primary` / `Backdrop/0`（Emby 的图片端点末段就是这样）
        kind: String,
        tag: String,
        max_width: u32,
    },
}

/// TMDB 图片的取图 URL：有 `FNTV_TMDB_SECRET` → 自建镜像 `/img/*`（签名轨）；
/// 无密钥（第三方 fork 构建）→ 直接走官网 `https://image.tmdb.org/*`。
pub fn tmdb_img_url(rest: &str, has_secret: bool) -> String {
    let clean = rest.trim_start_matches('/');
    if has_secret {
        format!("{TMDB_IMG_BASE}/img/{clean}")
    } else {
        format!("{TMDB_IMG_DIRECT}/{clean}")
    }
}

/// TMDB 准入密钥（编译期密封舱解封，离开作用域自动清零）。
pub fn tmdb_secret() -> Option<crate::secret_vault::ZeroizingSecret> {
    crate::mirror_sign::tmdb_secret()
}

/// Pixiv 图片的取图 URL：有 `FNTV_BGM_SECRET` → 自建镜像（签名轨）；
/// 无密钥（第三方 fork 构建）→ 直接走官网 `https://i.pximg.net/*`（请求时附官方 Referer）。
fn pixiv_img_url(rest: &str, has_secret: bool) -> String {
    let clean = rest.trim_start_matches('/');
    if has_secret {
        format!("{PIXIV_MIRROR_BASE}/{clean}")
    } else {
        format!("{PIXIV_IMG_DIRECT}/{clean}")
    }
}

/// [lc-1569] BGM 图片的取图 URL：有镜像密钥 → 自建镜像 `/img/*`（签名轨，与 API 同密钥）；
/// 无密钥 → 退回直连（其它网络环境/未配置时仍可用，与 bgm.rs 的「缺密钥降级」同哲学）。
fn bgm_img_url(rest: &str, has_secret: bool) -> String {
    if has_secret {
        format!("{BGM_MIRROR_BASE}/img/{rest}")
    } else {
        format!("{BGM_IMG_BASE}/{rest}")
    }
}

/// BGM 准入密钥（编译期密封舱解封，离开作用域自动清零）。
fn bgm_secret() -> Option<crate::secret_vault::ZeroizingSecret> {
    crate::mirror_sign::bgm_secret()
}

/// 相对路径安全闸：拒绝空段、`..`、反斜杠、控制字符（防穿透到上游别的路径）。
fn safe_rel(rel: &str) -> bool {
    if rel.is_empty() || rel.starts_with('/') {
        return false;
    }
    !rel.split('/').any(|seg| seg.is_empty() || seg == ".." || seg == "." || seg.contains('\\'))
        && !rel.chars().any(|c| c.is_control())
}

/// [lc-2354] 百分号解码（只用于 `/__gallery/` 分支）。
///
/// 为什么不用 `urlencoding` crate：项目当前没这个依赖，而为了一处解码引入一个
/// crate 不划算 — 逻辑就是「`%XX` → 字节，其余原样」，20 行够用。
///
/// 关键：**先按字节拼再整体 UTF-8 解**。逐段 `char` 解码会把中文（3 字节 %E4%B8%AD）
/// 拼成三个乱码字符。
fn percent_decode(s: &str) -> String {
    let bytes = s.as_bytes();
    let mut out: Vec<u8> = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            let hi = (bytes[i + 1] as char).to_digit(16);
            let lo = (bytes[i + 2] as char).to_digit(16);
            if let (Some(h), Some(l)) = (hi, lo) {
                out.push((h * 16 + l) as u8);
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn resolve_target(path: &str) -> Result<Target, (u16, String)> {    if path.is_empty() || path == "/" {
        return Err((400, "missing path".into()));
    }
    if let Some(rest) = path.strip_prefix("/__emby/") {
        /* [lc-2614] Emby / Jellyfin 图片：`/__emby/<accountId>/<itemId>/<kind>/<tag>/<maxWidth>`
           （kind 可能是 `Backdrop/0`，所以用定长切分：前两段 + 后两段，中间全部归 kind）。

           为什么必须走本代理：取图要带 `X-Emby-Token`，`<img>` 无法加请求头（直连必 401），
           而 token 拼进 URL 会进日志/截图/诊断包（与取流不用 api_key 同一个理由）。
           落盘缓存沿用 disk_cache 的统一池，缓存键带 account+item+tag —— tag 变了就是新图。 */
        let segs: Vec<&str> = rest.split('/').collect();
        if segs.len() < 5 {
            return Err((400, "bad emby img path".into()));
        }
        let n = segs.len();
        let account_id = segs[0];
        let item_id = segs[1];
        let tag = segs[n - 2];
        let max_width: u32 = segs[n - 1].parse().unwrap_or(400).min(3840);
        let kind = segs[2..n - 2].join("/");
        // 段合法性：与 emby_as_fn 的 guid 校验同口径（都是服务端 id）
        let ok_seg = |s: &str| !s.is_empty() && s.chars().all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_');
        if !ok_seg(account_id) || !ok_seg(item_id) || !ok_seg(tag) {
            return Err((400, "bad emby img id".into()));
        }
        if !matches!(kind.as_str(), "Primary" | "Backdrop" | "Thumb" | "Logo") && !kind.starts_with("Backdrop/") {
            return Err((400, "bad emby img kind".into()));
        }
        return Ok(Target::Emby {
            key: format!("img:emby:{account_id}:{item_id}:{kind}:{tag}:{max_width}"),
            account_id: account_id.to_string(),
            item_id: item_id.to_string(),
            kind,
            tag: tag.to_string(),
            max_width,
        });
    }
    if let Some(rest) = path.strip_prefix("/__dj/") {
        // [lc-2081] 短剧封面：任意 http(s) 图片 URL（base64url 编码进路径段）。
        // 封面域名随站源数十个且多为 heic（红果），统一走本代理：免混合内容拦截 +
        // 落盘缓存 + HEIC→JPEG 转码（heic.rs）。
        use base64::Engine as _;
        let decoded = base64::engine::general_purpose::URL_SAFE_NO_PAD
            .decode(rest)
            .map_err(|_| (400, "bad dj cover encoding".to_string()))?;
        let url = String::from_utf8(decoded).map_err(|_| (400, "bad dj cover url".to_string()))?;
        if !(url.starts_with("https://") || url.starts_with("http://")) {
            return Err((400, "bad dj cover scheme".into()));
        }
        // 键带版本：lc-2091 首版把 heic 原字节 / octet-stream 误缓存（v2 已换过一次），
        // lc-2109 修好混淆封面（剧果 XOR/AES）后再升 v3 —— 否则旧的乱码图仍被命中。
        // 旧条目 30 天 TTL 自然过期，不必扫盘清理。
        return Ok(Target::Public {
            key: format!("img:dj:v3:{rest}"),
            url,
        });
    }
    if let Some(rest) = path.strip_prefix("/__tmdb/") {
        if !safe_rel(rest) {
            return Err((400, "bad tmdb path".into()));
        }
        return Ok(Target::Public {
            key: format!("img:tmdb:{rest}"),
            url: tmdb_img_url(rest, tmdb_secret().is_some()),
        });
    }
    if let Some(rest) = path.strip_prefix("/__px/") {
        if !safe_rel(rest) {
            return Err((400, "bad pixiv path".into()));
        }
        return Ok(Target::Public {
            key: format!("img:px:{rest}"),
            url: pixiv_img_url(rest, bgm_secret().is_some()),
        });
    }
    if let Some(rest) = path.strip_prefix("/__cm/") {
        // [lc-2442] 社区图（img.690075.xyz 公开桶 c/ t/）：必须走本代理 —— 否则
        // <img> 直连外部 HTTP 图完全绕开 disk_cache，30 天后云端删了本地什么都没有。
        // 非官方构建（无自有服务密钥）直接拒绝，避免 fork 占用自建图床带宽。
        if !crate::mirror_sign::has_official_service_access() {
            return Err((404, "community image service disabled".into()));
        }
        if !safe_rel(rest) {
            return Err((400, "bad community path".into()));
        }
        return Ok(Target::Public {
            key: format!("img:cm:{rest}"),
            url: format!("{CM_IMG_BASE}/{rest}"),
        });
    }
    if let Some(rest) = path.strip_prefix("/__cover/") {
        // [library-cover] 本机自定义封面：文件名必须是单段白名单（无 `/`、无 `..`）。
        if rest.is_empty() || rest.contains('/') || !safe_rel(rest) {
            return Err((400, "bad cover path".into()));
        }
        return Ok(Target::Local(rest.to_string()));
    }
    if let Some(rest) = path.strip_prefix("/__gallery/") {
        // [lc-2354] 画廊「本地」tab：任意绝对路径的图片。
        // 与 /__cover/ 的区别：封面是 app_data_dir 下受控的单段文件名；画廊要显示用户
        // 指定目录里的真实绝对路径 → 必须独立分支，不能复用 Local（read_cover 会把它
        // 当 library-covers 下的文件名去拼，必然 404）。
        // 客户端把绝对路径整体 encodeURIComponent 后拼在 /__gallery/ 后面，这里解码还原
        //（Windows 盘符冒号、反斜杠、空格、中文都要解）。
        let decoded = percent_decode(rest);
        if decoded.is_empty() {
            return Err((400, "bad gallery path".into()));
        }
        return Ok(Target::Gallery(decoded));
    }
    if let Some(rest) = path.strip_prefix("/__bgm/") {
        if !safe_rel(rest) {
            return Err((400, "bad bgm path".into()));
        }
        // [lc-1414] 还原前端编码过的 `?`：客户端 bgmImg() 把查询串的 `?` 编成 `%3F`
        //   （自定义协议下 `?` 会被当成本地 URL 的 query 丢掉，所以只能在路径里带），
        //   这里必须**还原回 `?`**，否则上游 URL 变成
        //   `…/987268.jpg%3Fr=1743266811&hd=1` → **404**（实测：带 %3F 是 404、还原后 200）。
        //   这就是"评论头像全部裂图"的根因：Bangumi 头像 URL 基本都带 `?r=…&hd=1`。
        let rest = rest.replace("%3F", "?");
        // [lc-1569] lain.bgm.tv 在客户端侧被 DNS 污染（实测解析到 Facebook/Twitter 假 IP、
        //   连接必超时 ⇒ 评论/吐槽/关联整片裂图）。改走自建镜像 /img/*（签名轨）；无密钥退直连。
        return Ok(Target::Public {
            key: format!("img:bgm:{rest}"),
            url: bgm_img_url(&rest, bgm_secret().is_some()),
        });
    }
    Ok(Target::Nas(path.to_string()))
}

/// [lc-2091] 图片魔数嗅探：图床回 octet-stream 时矫正 Content-Type。
fn sniff_image_ct(bytes: &[u8]) -> Option<&'static str> {
    if bytes.len() < 12 {
        return None;
    }
    if bytes.starts_with(&[0xFF, 0xD8, 0xFF]) {
        return Some("image/jpeg");
    }
    if bytes.starts_with(&[0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A]) {
        return Some("image/png");
    }
    if bytes.starts_with(b"GIF87a") || bytes.starts_with(b"GIF89a") {
        return Some("image/gif");
    }
    if &bytes[..4] == b"RIFF" && &bytes[8..12] == b"WEBP" {
        return Some("image/webp");
    }
    if &bytes[4..8] == b"ftyp" {
        return None; // heic 由转码分支处理
    }
    None
}

/// [lc-2109] 剧果等站源的封面是**混淆过的二进制**（量测熵 7.91/8，CDN 带 Referer 反而
/// 403、无 Referer 回迷惑数据），WebView 当 octet-stream 拒渲染 ⇒ 整片裂图。
/// 逻辑照抄 guoapp `nativeDecodeCover`：
///   ① 已是图片 → 原样返回；
///   ② `Salted__` 前缀（OpenSSL 加盐）先剥 16 字节，再 AES-128-CBC（key/iv 见下）解、
///      去 PKCS#7 padding，解出图片格式则采用；
///   ③ 回退 **XOR**：密钥 `2019ysapp7527` 循环异或**前 100 字节**（实测剧果即命中此路）。
/// 解不出图片时原样返回（调用方按裂图占位，绝不 500）。
fn decode_obfuscated_image(data: &[u8]) -> Option<Vec<u8>> {
    if sniff_image_ct(data).is_some() || crate::heic::is_heic(data) {
        return None; // 本来就是图片
    }
    // ② AES-128-CBC
    let enc = if data.starts_with(b"Salted__") && data.len() > 16 {
        &data[16..]
    } else {
        data
    };
    if !enc.is_empty() && enc.len() <= 20 << 20 {
        use aes::cipher::{BlockDecryptMut, KeyIvInit};
        type Aes128CbcDec = cbc::Decryptor<aes::Aes128>;
        let mut buf = enc.to_vec();
        let pad = (16 - buf.len() % 16) % 16;
        buf.extend(std::iter::repeat(0u8).take(pad));
        if let Ok(plain) = Aes128CbcDec::new(b"f5d965df75336270".into(), b"97b60394abc2fbe1".into())
            .decrypt_padded_mut::<aes::cipher::block_padding::Pkcs7>(&mut buf)
        {
            let plain = plain.to_vec();
            if sniff_image_ct(&plain).is_some() || crate::heic::is_heic(&plain) {
                return Some(plain);
            }
        }
    }
    // ③ XOR（只作用于前 100 字节，其余原样）
    const XOR_KEY: &[u8] = b"2019ysapp7527";
    let mut plain = data.to_vec();
    for i in 0..plain.len().min(100) {
        plain[i] ^= XOR_KEY[i % XOR_KEY.len()];
    }
    if sniff_image_ct(&plain).is_some() || crate::heic::is_heic(&plain) {
        return Some(plain);
    }
    None
}

fn plain(status: u16, msg: &str) -> Response<Vec<u8>> {
    Response::builder()
        .status(status)
        .header("Content-Type", "text/plain")
        .body(msg.as_bytes().to_vec())
        .unwrap_or_else(|_| Response::builder().status(500).body(Vec::new()).unwrap())
}

/// [lc-2614] Emby / Jellyfin 图片代理：内存 → 磁盘 → 带鉴权抓取，成功即落盘。
///
/// 取图端点（实测 `probe_emby_probe2.txt` §2 全部 200）：
///   `GET {server}/Items/{itemId}/Images/{kind}?tag={tag}&maxWidth={w}&quality=90`
/// 鉴权走 `X-Emby-Token`（与 `emby::stream_headers` 同一个理由：URL 里不放 token）。
///
/// 失败语义：账号不存在 / 上游 4xx / 空 body → **404 + 纯文本**。
/// 不返回 500：一张海报取不到不该让前端看到「服务器错误」，`<img>` 对 404 也只是占位。
async fn proxy_emby(
    key: &str,
    account_id: &str,
    item_id: &str,
    kind: &str,
    tag: &str,
    max_width: u32,
) -> Response<Vec<u8>> {
    if let Some((ct, bytes)) = disk_cache::get(key) {
        return cached_response(&ct, bytes);
    }
    let Ok((acc, token)) = crate::emby::find_account(account_id) else {
        return plain(404, "emby account not found");
    };
    let url = format!(
        "{}/Items/{}/Images/{}?tag={}&maxWidth={}&quality=90",
        acc.url, item_id, kind, tag, max_width
    );
    let mut rb = http_client()
        .get(&url)
        .header("Accept", "image/*,*/*");
    for (k, v) in crate::emby::auth_headers(&token) {
        rb = rb.header(k, v);
    }
    let resp = match rb.send().await {
        Ok(r) => r,
        Err(e) => {
            crate::libmpv::trace(&format!("[img] emby 拉取失败 {key}: {e}"));
            return plain(404, "emby img upstream error");
        }
    };
    let status = resp.status().as_u16();
    if !(200..300).contains(&status) {
        crate::libmpv::trace(&format!("[img] emby 拉取失败 {key}: HTTP {status}"));
        return plain(404, "emby img not found");
    }
    let ct = resp
        .headers()
        .get("content-type")
        .and_then(|v| v.to_str().ok())
        .unwrap_or("image/jpeg")
        .to_lowercase();
    // 上游回 HTML/JSON（反代错误页 / 鉴权提示）不写盘、不缓存
    if ct.contains("text/html") || ct.contains("application/json") {
        return plain(404, "emby img non-image");
    }
    let bytes = resp.bytes().await.map(|b| b.to_vec()).unwrap_or_default();
    if bytes.is_empty() {
        return plain(404, "emby img empty");
    }
    // 魔数矫正：个别反代会把 Content-Type 抹成 octet-stream，WebView 会拒绝渲染
    let ct = if !ct.starts_with("image/") {
        sniff_image_ct(&bytes).unwrap_or("image/jpeg").to_string()
    } else {
        ct
    };
    disk_cache::put(key, &ct, &bytes);
    Response::builder()
        .status(200)
        .header("Content-Type", ct)
        .header("Cache-Control", "max-age=86400")
        .header("Access-Control-Allow-Origin", "*")
        .header("x-fntv-cache", "MISS")
        .body(bytes)
        .unwrap_or_else(|_| Response::builder().status(500).body(Vec::new()).unwrap())
}

/// 命中缓存的响应：200 + 内容类型 + 长缓存 + 可观测的 `x-fntv-cache: HIT`
/// [lc-123-rev5] 图片响应一律带 `Access-Control-Allow-Origin: *`：首页 hero 的**亮度采样**要把图
/// 放进 canvas 取像素（App.tsx sampleChromeTone），而图走 fntvimg 自定义协议
/// （mac `fntvimg://localhost` / win `http://fntvimg.localhost`）—— 页面源是 tauri:// 或
/// http://tauri.localhost ⇒ **跨源**：不回 ACAO 时画布被污染、getImageData 抛 SecurityError，
/// 采样永远落兜底。图都是公开图片，`*` 无暴露面（不带凭证）。
/// ⚠ 图片**没有 ETag、也不带 If-None-Match**（镜像侧 /img/* 永远没有 ETag，别把"没有"当异常）。
fn cached_response(ct: &str, bytes: Vec<u8>) -> Response<Vec<u8>> {
    Response::builder()
        .status(200)
        .header("Content-Type", ct)
        .header("Cache-Control", "max-age=86400")
        .header("Access-Control-Allow-Origin", "*")
        .header("x-fntv-cache", "HIT")
        .body(bytes)
        .unwrap_or_else(|_| Response::builder().status(500).body(Vec::new()).unwrap())
}

/// 免鉴权图片上游（TMDB 镜像 / Bangumi）：内存 → 磁盘 → 网络，成功即落盘。
async fn proxy_public(app: AppHandle, key: &str, url: &str) -> Response<Vec<u8>> {
    if let Some((ct, bytes)) = disk_cache::get(key) {
        return cached_response(&ct, bytes);
    }
    let (mut ct, mut bytes) = match fetch_public_image(url).await {
        Ok(v) => v,
        Err((status, msg)) => {
            crate::libmpv::trace(&format!("[img] dj 拉取失败 {key}: HTTP {status} {msg}"));
            return plain(status, &msg);
        }
    };
    // [lc-2109] 混淆封面解码：剧果等站源的图是 XOR/AES 混淆过的二进制（熵 7.91/8）。
    // 必须在 ct 矫正之前跑 —— 解完才知道真实格式。
    if let Some(real) = decode_obfuscated_image(&bytes) {
        let real_ct = sniff_image_ct(&real)
            .map(|s| s.to_string())
            .unwrap_or_else(|| "image/jpeg".to_string());
        crate::libmpv::trace(&format!(
            "[img] 混淆封面已解码 {} 字节 → {} 字节（{}，{key}）",
            bytes.len(),
            real.len(),
            real_ct
        ));
        ct = real_ct;
        bytes = real;
    }
    // [lc-2091] Content-Type 矫正：部分图床（剧果 lkkwip.cn 等）回 application/octet-stream，
    // WebView 的 <img> 对非 image/* 一律拒绝渲染（用户看到「裂图但日志全是成功」的根因）。
    // 按魔数嗅探矫正；嗅不出图魔数的不动（可能真是二进制）。
    if !ct.starts_with("image/") {
        if let Some(real) = sniff_image_ct(&bytes) {
            crate::libmpv::trace(&format!("[img] ct 矫正 {ct} → {real}（{key}）"));
            ct = real.to_string();
        }
    }
    // [lc-2081] HEIC 封面转码：红果等站源的封面是 image/heic（WebView2 不支持解码）。
    // 解码失败（libde265 缺失等）原样透传——前端按裂图占位，绝不 500。
    if ct.contains("heic") || crate::heic::is_heic(&bytes) {
        match tokio::task::spawn_blocking({
            let bytes = bytes.clone();
            move || crate::heic::heic_to_jpeg(&app, &bytes)
        })
        .await
        {
            Ok(Some(jpeg)) if !jpeg.is_empty() => {
                crate::libmpv::trace(&format!(
                    "[img] HEIC→JPEG {} 字节 → {} 字节（{key}）",
                    bytes.len(),
                    jpeg.len()
                ));
                ct = "image/jpeg".to_string();
                bytes = jpeg;
            }
            _ => {
                crate::libmpv::trace(&format!("[img] HEIC 转码失败/不可用，透传原格式 {}（{key}）", ct));
            }
        }
    }
    disk_cache::put(key, &ct, &bytes);
    crate::libmpv::trace(&format!("[img] MISS {key} → {} 字节（已落盘）", bytes.len()));
    Response::builder()
        .status(200)
        .header("Content-Type", ct)
        .header("Cache-Control", "max-age=86400")
        .header("Access-Control-Allow-Origin", "*")
        .header("x-fntv-cache", "MISS")
        .body(bytes)
        .unwrap_or_else(|_| Response::builder().status(500).body(Vec::new()).unwrap())
}

/// [lc-1569] 免鉴权图片的**网络抓取**（不含磁盘缓存；拆出来让 live 测试能直击网络）。
/// 镜像 URL（bgm.690075.xyz/img/*）自动挂准入三件套；直连 URL（lain.bgm.tv / TMDB 镜像）原样发。
///
/// [lc-2411] **5xx 退避重试**（1 次 / 600ms）。起因：用户报「剧照图片怎么裂开」。
///   日志实测 `tmdb.690075.xyz` 对同一批路径会**间歇性回 502** ——
///   连续 5 个 w780 全 502，紧接着同一批又全部 200；单独 curl 复测也全是 200。
///   属于上游 CDN 回源抖动，隔几百毫秒重试一次基本都能成。
///   原来只有 NAS 分支有 busy 限流重试（lc-1765），TMDB / BGM 这条公共路径完全没有 ——
///   一次抖动就永久裂到用户重开页面（失败不写盘，但这一轮渲染已经裂了）。
///   只重试 502（缓存层映射后只剩它代表"上游 5xx / 网络错误"；4xx 映射成原码，不重试）。
async fn fetch_public_image(url: &str) -> Result<(String, Vec<u8>), (u16, String)> {
    match fetch_public_image_once(url).await {
        Ok(v) => Ok(v),
        Err((status, msg)) => {
            if status != 502 {
                return Err((status, msg));
            }
            crate::libmpv::trace(&format!("[img] 上游 5xx，600ms 后重试一次: {msg}"));
            tokio::time::sleep(std::time::Duration::from_millis(600)).await;
            fetch_public_image_once(url).await
        }
    }
}

/// 单次抓取（不含重试外壳，由 `fetch_public_image` 调用 ≥1 次）。
async fn fetch_public_image_once(url: &str) -> Result<(String, Vec<u8>), (u16, String)> {
    let mut rb = public_client().get(url).header("accept", "image/*,*/*");
    if url.starts_with(BGM_MIRROR_BASE) {
        if let Some(secret) = bgm_secret() {
            rb = crate::mirror_sign::apply_auth(rb, &secret, "GET", &url[BGM_MIRROR_BASE.len()..], "");
        }
    } else if url.starts_with(TMDB_IMG_BASE) {
        if let Some(secret) = tmdb_secret() {
            rb = crate::mirror_sign::apply_auth(rb, &secret, "GET", &url[TMDB_IMG_BASE.len()..], "");
        }
    } else if url.starts_with(PIXIV_MIRROR_BASE) {
        if let Some(secret) = bgm_secret() {
            rb = crate::mirror_sign::apply_auth(rb, &secret, "GET", &url[PIXIV_MIRROR_BASE.len()..], "");
        }
    } else if url.starts_with(PIXIV_IMG_DIRECT) {
        rb = rb.header("referer", "https://www.pixiv.net/");
    }
    let resp = rb.send().await.map_err(|e| (502, format!("img upstream: {e}")))?;
    let status = resp.status().as_u16();
    if !(200..300).contains(&status) {
        return Err((502, format!("img upstream HTTP {status}")));
    }
    let ct = resp
        .headers()
        .get("content-type")
        .and_then(|v| v.to_str().ok())
        .unwrap_or("image/jpeg")
        .to_lowercase();
    // 上游返回的 HTML/JSON 错误页（防盗链/网关页）不写盘、不缓存，直接按缺失处理
    if ct.contains("text/html") || ct.contains("application/json") {
        return Err((404, "upstream returned non-image".into()));
    }
    let bytes = resp.bytes().await.map(|b| b.to_vec()).unwrap_or_default();
    if bytes.is_empty() {
        return Err((502, "upstream returned empty body".into()));
    }
    Ok((ct, bytes))
}

/// 校验 NAS `/v/api/v1/sys/img` 响应是否可作为图片返回并落盘。
/// 兼容缺少 `Content-Type` 或回 `application/octet-stream` 但魔数合法的图片；
/// 拦截非 2xx、空响应体以及无法嗅探出图片魔数的非 `image/*` 响应，避免脏数据落盘。
fn validate_nas_image_response(
    status: u16,
    raw_ct: &str,
    bytes: &[u8],
) -> Result<String, (u16, &'static str)> {
    if !(200..300).contains(&status) {
        let out_status = if (400..600).contains(&status) { status } else { 502 };
        return Err((out_status, "nas img non-2xx"));
    }
    if bytes.is_empty() {
        return Err((404, "nas img empty"));
    }
    let ct = raw_ct.trim().to_lowercase();
    if ct.starts_with("image/") {
        return Ok(ct);
    }
    if let Some(real) = sniff_image_ct(bytes) {
        return Ok(real.to_string());
    }
    Err((404, "nas img non-image"))
}

pub async fn handle(app: AppHandle, request: Request<Vec<u8>>) -> Response<Vec<u8>> {
    // Windows 形态：http://fntvimg.localhost/<poster 路径> → path 即图片相对路径
    let path = request.uri().path().to_string();
    // NAS 图可选宽度档位：满屏 hero / 详情头图可传 `?w=1920`，未传沿用默认 500
    let want_w = parse_nas_width(request.uri().query());
    let target = match resolve_target(&path) {
        Ok(t) => t,
        Err((status, msg)) => return plain(status, &msg),
    };

    // 优先先查本地文件与内存/磁盘缓存，命中零阻塞、绝不占用上游并发闸门（避免 6 个慢网请求堵死 100 张已缓存海报）
    let (key, nas_path) = match target {
        Target::Public { key, url } => {
            if let Some((ct, bytes)) = disk_cache::get(&key) {
                return cached_response(&ct, bytes);
            }
            let _permit = img_gate().acquire().await.ok();
            return proxy_public(app, &key, &url).await;
        }
        Target::Local(name) => {
            // [library-cover] 本机封面副本：直接读盘返回（无需登录/网络）。
            // 文件名带时间戳，换图即换 URL ⇒ 可以放心长缓存。
            return match crate::libcover::read_cover(&app, &name) {
                Some((ct, bytes)) => Response::builder()
                    .status(200)
                    .header("Content-Type", ct)
                    .header("Cache-Control", "max-age=86400")
                    .header("Access-Control-Allow-Origin", "*")
                    .body(bytes)
                    .unwrap_or_else(|_| Response::builder().status(500).body(Vec::new()).unwrap()),
                None => plain(404, "cover not found"),
            };
        }
        Target::Nas(p) => (nas_cache_key(&p, want_w), p),
        Target::Emby { key, account_id, item_id, kind, tag, max_width } => {
            if let Some((ct, bytes)) = disk_cache::get(&key) {
                return cached_response(&ct, bytes);
            }
            let _permit = img_gate().acquire().await.ok();
            return proxy_emby(&key, &account_id, &item_id, &kind, &tag, max_width).await;
        }
        Target::Gallery(abs) => {
            // [lc-2354] 画廊本地图片：直接读盘，不走 NAS / 不走网络。
            // 长缓存：用户库里的图不会变（路径作为 URL 的一部分，改了路径就是新 URL）。
            return match crate::gallery::read_local_image(&abs) {
                Ok((bytes, ct)) => Response::builder()
                    .status(200)
                    .header("Content-Type", ct)
                    .header("Cache-Control", "max-age=86400")
                    .header("Access-Control-Allow-Origin", "*")
                    .body(bytes)
                    .unwrap_or_else(|_| Response::builder().status(500).body(Vec::new()).unwrap()),
                Err(e) => plain(404, &format!("gallery image: {e}")),
            };
        }
    };

    // [lc-113] 命中本地缓存（内存 → 磁盘）直接返回，既省 NAS 往返也不占并发闸门
    if let Some((ct, bytes)) = disk_cache::get(&key) {
        return cached_response(&ct, bytes);
    }

    let cfg = app.state::<AppState>().config.read().await.clone();
    if cfg.server.is_empty() {
        return plain(503, "not logged in");
    }

    // [lc-114] 仅对真正需要访问上游网络的请求限流（避免压垮 NAS/镜像）
    let _permit = img_gate().acquire().await.ok();
    // 拿到许可后二次查缓存：排队期间可能已由并发同键请求写好缓存
    if let Some((ct, bytes)) = disk_cache::get(&key) {
        return cached_response(&ct, bytes);
    }
    // [lc-1765] 服务端缩放（借鉴飞鲸 `?w=400`）：sys/img 支持 w 参数出缩略图。
    // 此前拉原图（海报 webp 常见 1~5MB），公网 NAS 一次列表几百张直接把出带宽打爆，
    // NAS 回「System busy」限流（用户实测 play/info 都被连坐）→ 整片裂图。
    // 默认档（卡片/缩略图）走 w=500 且沿用旧缓存键 `img:nas:{p}`；满屏 hero / 详情头图等
    // 大尺寸场景允许显式传 `?w=1920`（独立缓存键 `img:nas:{p}?w=1920`，互不串图）。
    // [lc-1765] 外层是 busy 限流重试轮（continue 'nas 回到这里重新起一轮含重定向的请求），
    // 内层循环手动跟随重定向（带上鉴权头；最多 4 跳）。
    let mut busy_retries = 0u8;
    let mut final_resp;
    'nas: loop {
    final_resp = None;
    let mut current = format!(
        "{}{}{}?w={}",
        cfg.server.trim_end_matches('/'),
        "/v/api/v1/sys/img",
        nas_path,
        want_w
    );

    // 手动跟随重定向（带上鉴权头；最多 4 跳）
    for _ in 0..4 {
        let r = http_client()
            .get(&current)
            .header("Authorization", cfg.token.clone())
            .header(
                "Cookie",
                format!("mode=relay; Trim-MC-token={}", cfg.token),
            )
            .send()
            .await;
        match r {
            Ok(r) => {
                let st = r.status().as_u16();
                if matches!(st, 301 | 302 | 307 | 308) {
                    match r
                        .headers()
                        .get("location")
                        .and_then(|v| v.to_str().ok())
                        .map(|s| s.to_string())
                    {
                        Some(loc) if !loc.is_empty() => {
                            current = loc;
                            continue;
                        }
                        _ => break,
                    }
                }
                final_resp = Some(r);
                break;
            }
            Err(e) => {
                return plain(502, &format!("img proxy: {e}"));
            }
        }
    }

    let resp = match final_resp {
        Some(r) => {
            let status = r.status();
            let ct = r
                .headers()
                .get("content-type")
                .and_then(|v| v.to_str().ok())
                .unwrap_or("")
                .to_lowercase();
            let bytes = r.bytes().await.unwrap_or_default().to_vec();
            // 未鉴权/被打到错误页时 NAS 会返回 200+JSON/HTML（不是图片）。
            // [lc-1765] 「System busy」是 fnOS 的过载限流响应（公网被大图打爆时高频出现）：
            // <img> 不会按 Retry-After 自动重试，必须由本代理**内部退避重试**，
            // 否则一张图一旦撞上限流就永久裂到下次冷启动。重试 2 次（800ms / 2000ms 退避）。
            if ct.contains("application/json") || ct.contains("text/html") {
                let body_text = String::from_utf8_lossy(&bytes[..bytes.len().min(512)]).to_lowercase();
                let looks_busy = body_text.contains("system busy") || body_text.contains("busy");
                let looks_like_login = bytes.len() < 20_000 && (bytes.starts_with(b"<!DOCTYPE") || bytes.starts_with(b"<html"));
                if looks_busy && busy_retries < 2 {
                    busy_retries += 1;
                    let backoff = if busy_retries == 1 { 800 } else { 2000 };
                    crate::libmpv::trace(&format!(
                        "[img] NAS 限流（System busy），{backoff}ms 后第 {busy_retries}/2 次重试: {nas_path}"
                    ));
                    tokio::time::sleep(std::time::Duration::from_millis(backoff)).await;
                    continue 'nas;
                }
                if looks_like_login {
                    return Response::builder()
                        .status(503)
                        .header("Retry-After", "2")
                        .header("Content-Type", "text/plain")
                        .body(b"upstream returned html (rate-limited?)".to_vec())
                        .unwrap_or_else(|_| Response::builder().status(503).body(Vec::new()).unwrap());
                }
                return plain(404, "unauthorized or missing");
            }
            // 拦截非 2xx、空响应体与非图片响应，绝不写入缓存（否则 0 字节脏缓存会永久裂图）
            let final_ct = match validate_nas_image_response(status.as_u16(), &ct, &bytes) {
                Ok(c) => c,
                Err((err_status, reason)) => {
                    crate::libmpv::trace(&format!(
                        "[img] NAS 拉取无效不缓存: {nas_path} status={} ct={} len={} reason={reason}",
                        status.as_u16(),
                        ct,
                        bytes.len()
                    ));
                    return plain(err_status, reason);
                }
            };
            // [lc-113] 成功取到图片后写入缓存（内存 + 磁盘；后续同图零网络、重启后仍走盘）
            disk_cache::put(&key, &final_ct, &bytes);
            Response::builder()
                .status(status)
                .header("Content-Type", final_ct)
                .header("Cache-Control", "max-age=86400")
                .header("Access-Control-Allow-Origin", "*")
                .header("x-fntv-cache", "MISS")
                .body(bytes)
                .unwrap_or_else(|_| Response::builder().status(500).body(Vec::new()).unwrap())
        }
        None => plain(502, "img proxy: redirect loop"),
    };
    return resp;
    } // 'nas busy-retry round
}

#[cfg(test)]
mod tests {
    use super::{bgm_img_url, fetch_public_image, public_client, resolve_target, BGM_IMG_BASE, BGM_MIRROR_BASE, CM_IMG_BASE, TMDB_IMG_BASE};

    /// [lc-2109] 混淆封面解码：XOR 路径（剧果实测）与「已经是图片则不解」两条。
    #[test]
    fn obfuscated_cover_decode() {
        // ① 已是 JPEG → 不处理（返回 None，调用方原样透传）
        let jpeg = [0xFFu8, 0xD8, 0xFF, 0xE0, 0, 0x10, b'J', b'F'];
        assert!(super::decode_obfuscated_image(&jpeg).is_none());

        // ② 真实剧果样本：XOR 混淆的 JPEG（tests/artifacts 下，缺失则跳过）
        let sample = std::path::Path::new("../../tests/artifacts/jinguo_cover_enc.bin");
        if sample.is_file() {
            let enc = std::fs::read(sample).unwrap();
            let out = super::decode_obfuscated_image(&enc)
                .expect("XOR 混淆的剧果封面应能解出图片");
            assert_eq!(&out[..3], &[0xFF, 0xD8, 0xFF], "应解出 JPEG 魔数");
            assert!(out.len() > 1000, "解出的图过小: {}", out.len());
        }
    }

    /// [lc-2091] /__dj/ 路由：base64url 还原 + 仅放行 http(s)。
    #[test]
    fn dj_route_roundtrip_and_scheme_gate() {
        use base64::Engine as _;
        let url = "https://p3-reading-sign.fqnovelpic.com/novel-pic/abc~tplv-x:400:0.heic?x-signature=Ba%2B2";
        let b64 = base64::engine::general_purpose::URL_SAFE_NO_PAD.encode(url.as_bytes());
        let path = format!("/__dj/{b64}");
        match resolve_target(&path) {
            Ok(super::Target::Public { key, url: got }) => {
                assert_eq!(got, url);
                assert!(key.starts_with("img:dj:v3:"));
            }
            _ => panic!("__dj 应解析为 Public"),
        }
        // 非 http(s) 一律拒绝
        let evil = base64::engine::general_purpose::URL_SAFE_NO_PAD.encode(b"file:///c:/windows/win.ini");
        assert!(resolve_target(&format!("/__dj/{evil}")).is_err(), "file:// 必须拒绝");
        assert!(resolve_target("/__dj/!!!not-base64!!!").is_err(), "非法编码必须拒绝");
    }

    /// 真机冒烟（**默认忽略**）：
    ///   FNTV_TMDB_SECRET=<值> FNTV_BGM_SECRET=<值> cargo test --lib imgproto::tests::live_public_image_upstreams_work -- --ignored --nocapture
    /// 为什么需要它：图片从「WebView 直连图片域」改成「Rust 侧代理 + 落盘」后，**请求方从浏览器换成了
    /// 我们自己的 UA/Accept** —— 一旦某个 CDN 按 UA/Referer 403（症状是整片图裂，而且只在日志里看得见），
    /// 静态断言是查不出来的。这条把两个上游各拉一张真图钉住（tmdb 图路径从详情响应现取，不写死）。
    /// [lc-1569] BGM leg 改走自建镜像 /img/*（签名轨）—— lain.bgm.tv 直连已被 DNS 污染。
    #[tokio::test]
    #[ignore = "live network (+ FNTV_TMDB_SECRET / FNTV_BGM_SECRET)"]
    async fn live_public_image_upstreams_work() {
        // ── ① TMDB 图片域（镜像 /img/*，免签名）：先从详情响应里取一个真实 file_path ──
        let d = super::super::tmdb::tmdb_show_details(serde_json::json!({
            "mediaType": "tv", "trimId": "tm1399", "title": "权力的游戏"
        }))
        .await
        .expect("详情应成功（拿剧照路径用）");
        let path = d
            .get("backdrops")
            .and_then(|v| v.as_array())
            .and_then(|a| a.iter().find_map(|x| x.as_str()))
            .expect("应至少有一张剧照")
            .to_string();
        let url = format!("{TMDB_IMG_BASE}/img/t/p/w92{path}");
        let r = public_client().get(&url).send().await.expect("TMDB 图片请求失败");
        let st = r.status();
        let ct = r
            .headers()
            .get("content-type")
            .and_then(|v| v.to_str().ok())
            .unwrap_or("")
            .to_string();
        let n = r.bytes().await.map(|b| b.len()).unwrap_or(0);
        println!("tmdb img {url} → {st} {ct} {n}B");
        assert!(st.is_success(), "TMDB 图片域应 200（我们的 UA 不被拦）：{st}");
        assert!(ct.starts_with("image/"), "应是图片类型：{ct}");
        assert!(n > 100, "图片内容不应为空：{n}");

        // ── ② [lc-1569] Bangumi 图片：走**自建镜像** /img/*（签名轨）——
        //    lain.bgm.tv 在客户端侧已被 DNS 污染（直连必超时），不再直连测试。
        let rel = "pic/cover/l/d1/16/201973_EwPD6.jpg"; // 钉一张真实封面（2026-10-15 实测）
        let url = bgm_img_url(rel, true);
        let (ct, bytes) = fetch_public_image(&url).await.expect("BGM 镜像图片应可取到");
        println!("bgm img {url} → {ct} {}B", bytes.len());
        assert!(ct.starts_with("image/"), "应是图片类型：{ct}");
        assert!(bytes.len() > 100, "图片内容不应为空：{}", bytes.len());
        // 带查询串的头像形态（?r=…&hd=1 —— 历史上 %3F 事故的形态）也必须过：
        let rel2 = "pic/user/l/000/89/23/892340.jpg?r=1723268031&hd=1";
        let url2 = bgm_img_url(rel2, true);
        let (ct2, bytes2) = fetch_public_image(&url2).await.expect("带 query 的头像应可取到");
        println!("bgm avatar {url2} → {ct2} {}B", bytes2.len());
        assert!(ct2.starts_with("image/") && bytes2.len() > 100, "头像应是有效图片");
    }

    /// 路径闸门（不触网）：`__tmdb/__bgm/__px` 前缀解析 + `..`/反斜杠/空段一律拒绝。
    #[test]
    fn target_resolution_and_path_guard() {
        use super::{resolve_target, Target};
        match resolve_target("/__tmdb/t/p/w500/a.jpg").expect("应解析") {
            Target::Public { key, url } => {
                assert_eq!(key, "img:tmdb:t/p/w500/a.jpg");
                assert_eq!(url, super::tmdb_img_url("t/p/w500/a.jpg", super::tmdb_secret().is_some()));
            }
            _ => panic!("应是 Public 目标"),
        }
        match resolve_target("/__px/img-master/img/x_p0_master1200.jpg").expect("应解析") {
            Target::Public { key, url } => {
                assert_eq!(key, "img:px:img-master/img/x_p0_master1200.jpg");
                assert_eq!(
                    url,
                    super::pixiv_img_url("img-master/img/x_p0_master1200.jpg", super::bgm_secret().is_some())
                );
            }
            _ => panic!("应是 Public 目标"),
        }
        assert!(resolve_target("/__px/../secret.jpg").is_err(), "Pixiv 必须拒绝 ..");
        match resolve_target("/__bgm/pic/user/l/1.jpg").expect("应解析") {
            Target::Public { key, url } => {
                assert_eq!(key, "img:bgm:pic/user/l/1.jpg");
                // [lc-1569] URL 取决于环境里有没有镜像密钥（有 → 镜像 /img/*；无 → 直连），两边都算对
                assert_eq!(url, super::bgm_img_url("pic/user/l/1.jpg", super::bgm_secret().is_some()));
            }
            _ => panic!("应是 Public 目标"),
        }
        // NAS 分支不受影响（原样透传相对路径）
        match resolve_target("/f5/04/abc.webp").expect("应解析") {
            Target::Nas(p) => assert_eq!(p, "/f5/04/abc.webp"),
            _ => panic!("应是 Nas 目标"),
        }
        assert!(resolve_target("/__tmdb/../secret").is_err(), "必须拒绝 ..");
        assert!(resolve_target("/__tmdb/a//b.jpg").is_err(), "必须拒绝空段");
        assert!(resolve_target("/").is_err());
        // [lc-2442] 社区图分支：仅在具备官方服务密钥时放行，无密钥（fork 构建）一律拒绝
        if crate::mirror_sign::has_official_service_access() {
            match resolve_target("/__cm/c/img_ABCDEFGHIJKLMNOPQRSTUVWXYZ1.jpg").expect("应解析") {
                Target::Public { key, url } => {
                    assert_eq!(key, "img:cm:c/img_ABCDEFGHIJKLMNOPQRSTUVWXYZ1.jpg");
                    assert_eq!(url, format!("{CM_IMG_BASE}/c/img_ABCDEFGHIJKLMNOPQRSTUVWXYZ1.jpg"));
                }
                _ => panic!("应是 Public 目标"),
            }
        } else {
            assert!(resolve_target("/__cm/c/img_ABCDEFGHIJKLMNOPQRSTUVWXYZ1.jpg").is_err());
        }
        assert!(resolve_target("/__cm/../f/secret.jpg").is_err(), "社区分支同样拒绝 ..");
    }

    /// [lc-1569] 镜像/直连两分支（纯函数、不依赖环境）：有密钥 → 自建镜像；无密钥 → 官方直连。
    #[test]
    fn bgm_img_url_branches() {
        assert_eq!(bgm_img_url("pic/x.jpg", false), format!("{BGM_IMG_BASE}/pic/x.jpg"));
        assert_eq!(
            bgm_img_url("pic/x.jpg?r=1&hd=1", true),
            format!("{BGM_MIRROR_BASE}/img/pic/x.jpg?r=1&hd=1")
        );
        assert_eq!(
            super::tmdb_img_url("t/p/w500/a.jpg", false),
            format!("{}/t/p/w500/a.jpg", super::TMDB_IMG_DIRECT)
        );
        assert_eq!(
            super::tmdb_img_url("t/p/w500/a.jpg", true),
            format!("{TMDB_IMG_BASE}/img/t/p/w500/a.jpg")
        );
        assert_eq!(
            super::pixiv_img_url("img-original/img/a.jpg", false),
            format!("{}/img-original/img/a.jpg", super::PIXIV_IMG_DIRECT)
        );
        assert_eq!(
            super::pixiv_img_url("img-original/img/a.jpg", true),
            format!("{}/img-original/img/a.jpg", super::PIXIV_MIRROR_BASE)
        );
    }

    /// [lc-2614] `/__emby/` 路由解析 —— 这是「Emby 海报能不能显示」的唯一入口。
    ///
    /// 两个必须锁住的点：
    ///   ① `kind` 可能是 **两段**（`Backdrop/0`），不能按固定下标切；
    ///   ② 非法段（空 / 含奇怪字符 / 未知 kind）必须被拒，否则会拼出打向
    ///      Emby 的畸形路径（把 token 带到一个意外端点）。
    #[test]
    fn emby_route_parses_both_kinds() {
        // Primary（四段 kind）
        let path = "/__emby/ms-1a2186dbb89/2809/Primary/162eea8a698562b84101ab728930980d/400";
        match resolve_target(path) {
            Ok(super::Target::Emby { key, account_id, item_id, kind, tag, max_width }) => {
                assert_eq!(account_id, "ms-1a2186dbb89");
                assert_eq!(item_id, "2809");
                assert_eq!(kind, "Primary");
                assert_eq!(tag, "162eea8a698562b84101ab728930980d");
                assert_eq!(max_width, 400);
                assert!(key.starts_with("img:emby:"), "{key}");
                // 缓存键必须把 tag 算进去：tag 变了就是新图，不能命中旧缓存
                assert!(key.contains(&tag), "缓存键要含 tag: {key}");
            }
            other => panic!("Primary 应解析为 Emby，实际 {:?}", other.map(|_| ())),
        }

        // Backdrop/0（kind 本身含斜杠）—— 这是最容易解析错的一种
        let path = "/__emby/ms-abc/28/Backdrop/0/f1d92913d00ff4eb9bb6005de1efdb6e/1280";
        match resolve_target(path) {
            Ok(super::Target::Emby { item_id, kind, tag, max_width, .. }) => {
                assert_eq!(item_id, "28");
                assert_eq!(kind, "Backdrop/0", "kind 必须保留中间的斜杠");
                assert_eq!(tag, "f1d92913d00ff4eb9bb6005de1efdb6e");
                assert_eq!(max_width, 1280);
            }
            _ => panic!("Backdrop/0 应解析为 Emby"),
        }
    }

    /// [lc-2614] 非法/畸形路径必须被拒（不能拼出打向 Emby 的畸形端点）。
    #[test]
    fn emby_route_rejects_bad_paths() {
        // 段数不足
        assert!(resolve_target("/__emby/ms-1/2809/Primary").is_err());
        assert!(resolve_target("/__emby/ms-1").is_err());
        // 未知 kind
        assert!(resolve_target("/__emby/ms-1/1/Hack/x/400").is_err());
        // 非法 id 段（含点/空格）
        assert!(resolve_target("/__emby/ms.1/1/Primary/x/400").is_err());
        assert!(resolve_target("/__emby/ms 1/1/Primary/x/400").is_err());
        assert!(resolve_target("/__emby/ms-1/1/Primary//400").is_err());
        // maxWidth 非法 → 兜底 400（不报错，宽高不该拦图片）
        match resolve_target("/__emby/ms-1/1/Primary/t/notanumber") {
            Ok(super::Target::Emby { max_width, .. }) => assert_eq!(max_width, 400),
            _ => panic!("非法宽度应兜底而非报错"),
        }
        // 过大宽度要夹到 3840（防上游生成超大图）
        match resolve_target("/__emby/ms-1/1/Primary/t/99999") {
            Ok(super::Target::Emby { max_width, .. }) => assert_eq!(max_width, 3840),
            _ => panic!("超大宽度应被夹"),
        }
    }

    /// NAS 图片代理宽度参数解析与缓存键兼容：
    /// - 缺省/非法 → 默认 500，缓存键沿用历史 `img:nas:{path}`（老用户缓存零失效）；
    /// - 有效非默认档 → 夹紧到 100..=3840，缓存键追加 `?w={w}` 与默认档隔离。
    #[test]
    fn nas_width_query_and_cache_key() {
        use super::{nas_cache_key, parse_nas_width};

        assert_eq!(parse_nas_width(None), 500);
        assert_eq!(parse_nas_width(Some("")), 500);
        assert_eq!(parse_nas_width(Some("foo=1")), 500);
        assert_eq!(parse_nas_width(Some("w=")), 500);
        assert_eq!(parse_nas_width(Some("w=abc")), 500);
        assert_eq!(parse_nas_width(Some("w=-100")), 500);

        assert_eq!(parse_nas_width(Some("w=1920")), 1920);
        assert_eq!(parse_nas_width(Some("foo=1&w=1280&bar=2")), 1280);
        assert_eq!(parse_nas_width(Some("w=0")), 100);
        assert_eq!(parse_nas_width(Some("w=50")), 100);
        assert_eq!(parse_nas_width(Some("w=99999")), 3840);

        assert_eq!(nas_cache_key("/f5/04/abc.webp", 500), "img:nas:/f5/04/abc.webp");
        assert_eq!(
            nas_cache_key("/f5/04/abc.webp", 1920),
            "img:nas:/f5/04/abc.webp?w=1920"
        );
    }

    /// NAS 图片代理响应校验：拦截非 2xx、空响应体及非图片内容；兼容缺省/octet-stream 但魔数合法的图片。
    #[test]
    fn nas_image_response_validation() {
        use super::validate_nas_image_response;

        let valid_jpeg = [0xFFu8, 0xD8, 0xFF, 0xE0, 0, 0x10, b'J', b'F', b'I', b'F', 0, 1];
        let valid_webp = b"RIFF\x24\x00\x00\x00WEBPxxxx";

        // 正常 200 image/*
        assert_eq!(
            validate_nas_image_response(200, "image/webp", valid_webp),
            Ok("image/webp".to_string())
        );
        // 缺少 Content-Type 或 octet-stream，但魔数合法 → 嗅探矫正
        assert_eq!(
            validate_nas_image_response(200, "", &valid_jpeg),
            Ok("image/jpeg".to_string())
        );
        assert_eq!(
            validate_nas_image_response(200, "application/octet-stream", valid_webp),
            Ok("image/webp".to_string())
        );
        // 0 字节响应体 → 拒绝（绝不落盘）
        assert!(validate_nas_image_response(200, "image/jpeg", &[]).is_err());
        assert!(validate_nas_image_response(200, "", &[]).is_err());
        // 非 2xx 状态码 → 拒绝（即使带 image/*）
        assert_eq!(
            validate_nas_image_response(404, "image/jpeg", &valid_jpeg).unwrap_err().0,
            404
        );
        assert_eq!(
            validate_nas_image_response(500, "", &[]).unwrap_err().0,
            500
        );
        // 非图片且魔数不匹配 → 拒绝
        assert!(validate_nas_image_response(200, "text/plain", b"not an image").is_err());
        assert!(validate_nas_image_response(200, "", b"error body bytes").is_err());
    }
}
