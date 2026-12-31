//! 应用配置：app_data_dir/config.json。PoC 默认复用 Fntv-Plus 的 mpv / Go 代理分发。

use serde::{Deserialize, Serialize};

// ───────────────────────── [访问码] 磁盘加密 ─────────────────────────
//
// 背景：旧项目 Fntv-Plus 的 `fn_config/config.ts` 把访问码用 AES-256-CBC 加密后写进
// config.json（密钥是源码里的固定 32 字符串，IV 全零）。AniBox 之前是明文落盘，本模块
// 补齐等价能力。
//
// 方案：AES-256-GCM（带认证标签，能发现篡改/损坏），密钥由**与旧项目相同的固定种子**
// SHA-256 派生（不直接把种子当密钥用，也不把密钥/明文/密文写进任何日志或错误信息）。
// 存储格式：`enc:v1:<base64(nonce[12] || ciphertext+tag)>`。
// 兼容：读到无前缀的值按旧明文处理；下次 save 时自动转成密文。空值仍存空串。
const ACCESS_CODE_ENC_PREFIX: &str = "enc:v1:";
/// 与 Fntv-Plus 相同的密钥种子（仅用于 KDF；换掉会导致旧密文无法解密，勿改）。
const ACCESS_CODE_KEY_SEED: &str = "U2XDcFsV6rdTE9wB5ZHvy6BW9hBTKJ1H";
const ACCESS_CODE_NONCE_LEN: usize = 12;

fn access_code_key() -> [u8; 32] {
    use sha2::{Digest, Sha256};
    let mut hasher = Sha256::new();
    hasher.update(ACCESS_CODE_KEY_SEED.as_bytes());
    hasher.finalize().into()
}

/// 访问码是否已是本模块产出的密文格式。
pub fn is_encrypted_access_code(value: &str) -> bool {
    value.starts_with(ACCESS_CODE_ENC_PREFIX)
}

/// 通用 seal：任意本地敏感串 → `enc:v1:<base64(nonce||ct)>`（与访问码同一密钥/格式）。
/// [lc-2402] 社区 v2 的会话 token 落盘走这里；空串保持空串、已带前缀原样返回。
pub fn seal(plain: &str) -> String {
    encrypt_access_code(plain)
}

/// 通用 unseal：`enc:v1:` 密文 → 明文；无前缀按旧明文原样返回；损坏返回空串。
pub fn unseal(stored: &str) -> String {
    decrypt_access_code(stored)
}

/// 加密访问码。空串保持空串（表示未设置）；已带前缀的值原样返回（避免重复加密）。
pub fn encrypt_access_code(plain: &str) -> String {
    use aes_gcm::aead::{Aead, KeyInit};
    use aes_gcm::{Aes256Gcm, Nonce};
    use base64::Engine as _;

    if plain.is_empty() || is_encrypted_access_code(plain) {
        return plain.to_string();
    }
    let cipher = Aes256Gcm::new_from_slice(&access_code_key()).expect("AES-256 密钥长度固定");
    let nonce_bytes: [u8; ACCESS_CODE_NONCE_LEN] = rand::random();
    let nonce = Nonce::from_slice(&nonce_bytes);
    // 只有超长（> 2^36 字节）才会失败，正常访问码不可能触发。
    let ciphertext = cipher
        .encrypt(nonce, plain.as_bytes())
        .expect("AES-256-GCM 加密失败");
    let mut blob = Vec::with_capacity(ACCESS_CODE_NONCE_LEN + ciphertext.len());
    blob.extend_from_slice(&nonce_bytes);
    blob.extend_from_slice(&ciphertext);
    format!(
        "{}{}",
        ACCESS_CODE_ENC_PREFIX,
        base64::engine::general_purpose::STANDARD.encode(blob)
    )
}

/// 解密访问码。无前缀 = 旧明文，原样返回；损坏/无法解密的密文返回空串
/// （与旧项目 decryptSafe 一致：单字段失败不炸整个配置读取）。
pub fn decrypt_access_code(stored: &str) -> String {
    use aes_gcm::aead::{Aead, KeyInit};
    use aes_gcm::{Aes256Gcm, Nonce};
    use base64::Engine as _;

    if stored.is_empty() {
        return String::new();
    }
    let Some(encoded) = stored.strip_prefix(ACCESS_CODE_ENC_PREFIX) else {
        return stored.to_string();
    };
    let Ok(blob) = base64::engine::general_purpose::STANDARD.decode(encoded) else {
        return String::new();
    };
    if blob.len() <= ACCESS_CODE_NONCE_LEN {
        return String::new();
    }
    let (nonce_bytes, ciphertext) = blob.split_at(ACCESS_CODE_NONCE_LEN);
    let cipher = Aes256Gcm::new_from_slice(&access_code_key()).expect("AES-256 密钥长度固定");
    match cipher.decrypt(Nonce::from_slice(nonce_bytes), ciphertext) {
        Ok(plain) => String::from_utf8(plain).unwrap_or_default(),
        Err(_) => String::new(),
    }
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct Config {
    /// NAS 地址，如 http://192.168.31.170:18888
    #[serde(default)]
    pub server: String,
    #[serde(default)]
    pub username: String,
    #[serde(default)]
    pub token: String,
    /// 记住的密码（勾选「记住密码」时随 config.json 落盘，与 token 同级；后续可迁 keyring 凭据库）
    #[serde(default)]
    pub password: String,
    /// [访问码] fnOS 网关「应用访问码」：留空表示服务器未开启门禁。
    /// 与旧项目一致，登录时用于预验证并在启动时重建网关会话（敏感值不写日志）。
    /// **内存中始终是明文**；落盘时由 `for_disk` 加密为 `enc:v1:<base64>`（见本文件顶部）。
    #[serde(default)]
    pub access_code: String,
    /// 启动自动登录：token 失效时用记住的密码静默重登（依赖 password 非空）
    #[serde(default)]
    pub auto_login: bool,
    #[serde(default = "default_mpv")]
    pub mpv_path: String,
    /// 播放器类型："mpv"（随包自带，默认）| "potplayer"（本机安装的 PotPlayer）
    /// 老 config.json 无此键 → 默认 mpv，行为与接入前完全一致。
    #[serde(default = "default_player_kind")]
    pub player_kind: String,
    /// PotPlayer 可执行文件路径（空 = 自动探测常见安装位置）
    #[serde(default)]
    pub potplayer_path: String,
    #[serde(default = "default_proxy")]
    pub proxy_path: String,
    /// 对齐 Fntv-Plus cfg.nasProxyEnabled（useNasLocal 参数）
    #[serde(default)]
    pub nas_proxy_enabled: bool,
    /// 图片/数据落盘缓存上限（MB；**0 = 不限**）。落盘目录 = app_data_dir/cache（见 disk_cache.rs）。
    /// 设置面板「缓存」一栏读写它；超上限按最后访问时间 LRU 淘汰。
    #[serde(default = "default_cache_limit_mb")]
    pub cache_limit_mb: u64,

    /* ── [lc-1434] 设置面板新增项（原 Fntv-Plus 设置面板的同名功能）──
       全部带 serde default：老 config.json 里没有这些键时按默认值走，**不需要迁移脚本**。 */
    /// 关闭按钮行为："exit"（直接退出）| "tray"（最小化到托盘）| "ask"（每次询问，默认）
    #[serde(default = "default_exit_mode")]
    pub exit_mode: String,
    /// 性能模式：关动画、关磨砂（低配机救急）。纯前端开关，存这里是为了跨设备/重启保持
    #[serde(default)]
    pub perf_mode: bool,
    /// 首页轮播是否用影片透明 Logo 代替文字标题（飞牛条目自带 logo，见 lc-570）
    #[serde(default = "default_true")]
    pub carousel_logo: bool,
    /// 是否开启 TMDB 4K 高清剧照（original 原图；关闭时使用 w1280 节省内存）
    #[serde(default)]
    pub hd_stills_4k: bool,
    /// [lc-2247] 电影详情页版式："editorial"（双栏杂志风，默认，lc-2293 起）| "classic"（满幅头图旧版）。
    /// 目前只对**电影**生效，剧集详情页不受影响。纯前端开关，存这里以便重启保持。
    #[serde(default = "default_movie_detail_style")]
    pub movie_detail_style: String,
    /// [lc-2372] 首页轮播样式："misty"（横滑满屏海报，默认，与加入前行为一致）|
    /// "spotlight"（放映厅：背景交叉淡入 + 居中信息块 + 右侧竖排进度点；复刻 Polaris）。
    /// 纯前端开关，存这里以便重启保持。
    #[serde(default = "default_carousel_style")]
    pub carousel_style: String,
    /// [lc-2396] 详情页版式（剧集与电影共用）："original"（原有版式，默认，行为一字未改）|
    /// "polaris"（全屏遮罩 + Ken Burns 背景 + 玻璃控制台；复刻 Polaris Player 5.2.8 详情页）。
    /// 纯前端开关，存这里以便重启保持。
    #[serde(default = "default_detail_style")]
    pub detail_style: String,
    /// 启动页："home"（首页，默认）| "discover"（发现页）
    /// 历史取值 "continue" 已移除；老 config 读到后由前端归一为 home。
    #[serde(default = "default_launch_page")]
    pub launch_page: String,
    /// [lc-1515] Bangumi 个人 Access Token（追番状态同步用；用户手动粘贴，本地保存）
    #[serde(default)]
    pub bgm_token: String,
    /// [lc-1660] 是否「记住上次账号」：false 时**磁盘上不保留** bgm_token（内存中仍保留，供本次会话使用）。
    /// 老 config.json 无此键 → 默认 true（与历史行为一致，token 继续落盘）。
    #[serde(default = "default_true")]
    pub bgm_remember: bool,
    /// [lc-1660] 最近一次校验成功的 Bangumi 用户名（缓存，供网络/镜像失败时状态接口回显）。
    #[serde(default)]
    pub bgm_username: String,

    /* ── [lc-1561] 自建弹幕接口（danmu_api）──
       已全量剔除内置 Node.js danmu_api：填写自部署地址时优先走自建源（支持多元聚合），
       留空或未命中时自动走纯 Rust 的 B站 / 腾讯 / 爱奇艺 / 弹弹play 链路。 */
    /// 自建弹幕接口开关（默认开启）
    #[serde(default = "default_true")]
    pub danmu_api_enabled: bool,
    /// 自建弹幕源多元聚合开关（默认开启）：命中同作品多个平台官方条目时
    /// （如腾讯/B站/优酷/爱奇艺等），并发拉取各平台并按条目去重合并；关闭则取首个命中。
    #[serde(default = "default_true")]
    pub danmu_multi_aggregate: bool,
    /// 多元聚合允许的平台键列表（空 = 全部平台；如 ["bilibili","tencent","youku","iqiyi"]）。
    #[serde(default = "default_danmu_multi_platforms")]
    pub danmu_multi_platforms: Vec<String>,
    /// 单集多元聚合最高条数上限（0 = 不限；默认 50000，防超长电影 10w+ 条卡顿/爆内存）。
    #[serde(default = "default_danmu_multi_max_count")]
    pub danmu_multi_max_count: usize,
    /// [lc-1753] 在线资源搜索开关（默认关闭）：设置面板开启前展示「不存储、不分发
    /// 任何资源」声明；开启后才在无资源的剧集/动漫详情页显示在线资源搜索面板。
    /// 内容全部来自用户自行添加的第三方规则/采集源，本软件不内置任何源。
    #[serde(default)]
    pub webrs_panel_enabled: bool,
    /// 单地址（恒等于 bases[0]，兼容旧读取方与 uosc conf 同步）
    #[serde(default)]
    pub danmu_api_base: String,
    /// 多地址列表（故障转移；主仓库上限 4 条）
    #[serde(default)]
    pub danmu_api_bases: Vec<String>,
    /// [lc-1788] 弹弹play 自定义凭证（AppId/Secret）：留空=用应用内置共享凭证；
    /// 填写则**优先于内置**（lua dd_custom_credentials 命中即覆盖）。只存本机 config.json，
    /// 绝不写 portable_config 的 uosc_danmaku.conf（该目录随包分发，见 sync_lua_gate 注释）。
    #[serde(default)]
    pub danmu_dd_app_id: String,
    #[serde(default)]
    pub danmu_dd_app_secret: String,
    /* ── [lc-2353] 外部平台弹幕源开关（腾讯 / 爱奇艺 / 优酷）──
       三个平台与「自建源 + B站 + 弹弹play」并行叠加，各自独立开关。
       实现见 src-tauri/assets/{tencent,iqiyi,youku}-danmaku.cjs。

       默认值取舍：
         - 腾讯、爱奇艺 **默认开**：两者都能按番名自动搜（360kan / iqiyi 搜索），
           零配置可用，实测有真实价值（狂飙爱奇艺 18089 条、鬼灭腾讯 39004 条）。
         - 优酷 **默认关**：它没有可用搜索接口，只能按 vid 拉，
           自动链路永远拿不到 vid → 开着只会每次多两跳无用 HTTP（取 cna/_m_h5_tk）。
           只有显式指定 vid 的场景才需要它。 */
    /// 腾讯视频弹幕源（360kan 取 vid → dm.video.qq.com）
    #[serde(default = "default_true")]
    pub danmu_tencent_enabled: bool,
    /// 爱奇艺弹幕源（search.video.iqiyi.com → cmts.iqiyi.com，零签名）
    #[serde(default = "default_true")]
    pub danmu_iqiyi_enabled: bool,
    /// 优酷弹幕源（mtop 签名；**仅按 vid 拉，无搜索**，故默认关闭）
    #[serde(default)]
    pub danmu_youku_enabled: bool,
    /// [lc-2356/2358] Pixiv 登录凭据（**每用户自带**，绝不内置共享）。
    ///
    /// 存的是**浏览器里的 cookie 串**（`PHPSESSID=...` 那一段），不是 refresh_token。
    /// 理由（实测对比）：
    ///   · refresh_token 要用户自己去抓 OAuth 流程，小白做不了；
    ///   · cookie 只需「登录 pixiv 后从 F12 复制 Cookie」，Shaft 也是这么做的；
    ///   · 两者在我们这里的用途相同：解锁关注新作/收藏/账号信息这些登录态接口。
    ///
    /// 留空 = 只用不登录可用的排行/搜索/详情（已覆盖画廊全部需求，实测三条全 200）。
    /// 填写 = 额外解锁 `follow_latest/illust` 等（实测匿名 400 / 登录 200+127KB）。
    ///
    /// **只存本机 config.json，绝不入库、绝不写日志、绝不回显**。
    #[serde(default)]
    pub pixiv_cookie: String,
    /// [lc-2362] Pixiv 访问代理（**只给 pixiv.rs 用**，不影响其它网络请求）。
    ///
    /// 背景：实测本机到 `www.pixiv.net` 的 TCP 443 在 **TLS 握手阶段被 RST**
    /// （不只是 DNS 污染 —— 硬填真实 Cloudflare IP、不带 SNI 都照样 RST），
    /// 而 `UDP 53` 也不通导致原项目用的 QUIC 路线（Cronet）物理不可用。
    /// **唯一能通的路径是代理**。
    ///
    /// 格式：`http://127.0.0.1:端口` 或 `socks5://127.0.0.1:端口`（也支持带 `user:pass@`）。
    /// 留空 = 不启用（此时读 `HTTPS_PROXY` 环境变量兜底）。
    /// 只存本机 config.json，绝不入库、绝不写日志明文（见 `mask_proxy`）。
    #[serde(default)]
    pub pixiv_proxy: String,
    // [lc-2056] danmu_dd_fallback_below（兜底阈值）已随 [lc-2166]「三源全拉」退役删除：
    // 弹弹play 恒拉叠加，不再有「主源少于 N 条才兜底」的判定。旧 config.json 里残留的
    // 该键无 deny_unknown_fields，serde 反序列化时静默忽略。
    /// [lc-1789] 字幕源自定义密钥（设置面板「自定义密钥」区）：留空=内置共享；
    /// 填写则**优先于内置**（effective 链第一层）。只存本机 config.json。
    #[serde(default)]
    pub sub_assrt_token: String,
    #[serde(default)]
    pub sub_osub_key: String,
    /// [lc-1790] ACG 字幕论坛（bbs.acgrip.com，Discuz）账号：登录换 Cookie 后搜索/下载。
    #[serde(default)]
    pub acg_user: String,
    #[serde(default)]
    pub acg_pass: String,
    /// [lc-1791] SubHD 账号（邮箱/密码；下载需免费账号，搜索免登录）。
    #[serde(default)]
    pub subhd_email: String,
    #[serde(default)]
    pub subhd_pass: String,
    /// 弹幕引擎："node"（默认，行为与接入前完全一致）| "rust"（Rust 直接接管 22347，
    /// 自建源三跳由 Rust 实现，B站/字幕端点反代到内部 Node 端口）。
    /// 环境变量 `ANIBOX_DANMAKU_ENGINE=rust` 可临时覆盖（便于测试）。
    #[serde(default = "default_danmu_engine")]
    pub danmu_engine: String,

    /* ── [lc-1599] 应用内反馈（工单制）── */
    /// 反馈系统匿名设备 ID：首次提交反馈时生成 32 位 hex 随机串并落盘（不要求密码学强度）。
    /// 仅用于把同一台设备的工单归组（「我的工单」状态查询），不含任何个人信息。
    #[serde(default)]
    pub feedback_aid: String,

    /* ── [lc-1661] 日志设置（独立报错日志 + 调试开关 + 组件过滤）──
       老 config.json 无这些键 → serde default：debug=true（保持原有常开行为）、
       modules 为空 = 全开。不需要迁移脚本。 */
    /// 调试日志总开关：false 时普通 info/debug 不再写 anibox.log；
    /// WARN/ERROR 级仍写 anibox-error.log（独立报错日志不受此开关影响）。
    #[serde(default = "default_true")]
    pub log_debug: bool,
    /// 组件级日志开关（键：mpv/bgm/mirror/feedback/history/webrs/other）。
    /// 缺省（空 map / 缺键）视为全开。
    #[serde(default)]
    pub log_modules: std::collections::BTreeMap<String, bool>,

    /* ── [lc-1662] 匿名使用统计开关 ──
       旧项目 `statsEnabled` 口径：**默认开启**（`getStatsEnabled()` 返回 `statsEnabled !== false`）。
       说明文案（旧项目「关于」页）：仅上报「随机匿名 ID + 版本号 + 系统类型 + 日期」，
       不含账号 / IP / 媒体库 / 文件路径；每天最多一次，可随时关闭。 */
    #[serde(default = "default_true")]
    pub usage_stats_enabled: bool,
    /// [lc-1663] 机器级匿名 ID（系统机器标识 SHA-256 前 31 位 hex；拿不到时回退 32 位随机 hex）。
    #[serde(default)]
    pub usage_stats_anon_id: String,
    /// 上次上报日期 YYYY-MM-DD（空 = 从未上报）
    #[serde(default)]
    pub usage_stats_last_ping_day: String,
    /// 上次上报是否成功（仅用于状态展示）
    #[serde(default)]
    pub usage_stats_last_ping_ok: bool,
    /// 上报失败攒下的欠报日期（YYYY-MM-DD，最多 7 天，网络恢复后补发）
    #[serde(default)]
    pub usage_stats_pending_days: Vec<String>,

    /* ── [gamepad] 全局手柄（原生 gilrs 监听，mpv/PotPlayer 在前台时同样可用）──
       全部带 serde default：老 config.json 没有这些键时按默认值走，**不需要迁移脚本**。
       语义与取值范围见设置面板契约（get_settings/set_settings 做白名单 + clamp）。 */
    /// 手柄总开关（默认开：接上手柄即可直接使用；用户可在设置里显式关闭）
    /// 注意：bool 的 `#[serde(default)]` 默认 false，这里必须用自定义默认函数，
    /// 否则旧 config.json 缺该字段时会回落到 false。
    #[serde(default = "default_gamepad_enabled")]
    pub gamepad_enabled: bool,
    /// 左摇杆死区（0.10–0.50，默认 0.30）：模长低于此值视为回中
    #[serde(default = "default_gamepad_deadzone")]
    pub gamepad_deadzone: f32,
    /// 方向触发阈值（0.20–0.80，默认 0.40）：单轴绝对值达到才判为该方向
    #[serde(default = "default_gamepad_direction_threshold")]
    pub gamepad_direction_threshold: f32,
    /// 长按首次重复延迟（毫秒，100–800，默认 320）
    #[serde(default = "default_gamepad_repeat_delay")]
    pub gamepad_repeat_delay: u32,
    /// 长按重复间隔（毫秒，50–400，默认 130）
    #[serde(default = "default_gamepad_repeat_interval")]
    pub gamepad_repeat_interval: u32,

    /* ── [ui-opacity] 界面透明度（设置面板「外观」）──
       纯前端外观项，存这里是为了重启后保持；老 config.json 缺该键 → 默认 85。 */
    /// 界面不透明度百分比（60–100，默认 85）：应用外壳底色与侧栏玻璃面板。
    #[serde(default = "default_ui_opacity")]
    pub ui_opacity: u8,

    /* ── [lc-1909] 播放打开方式（设置面板）──
       "app" = 软件内播放（默认：点播放 mpv 窗口被精确钉到前端视频区域矩形上，视觉内嵌）；
       "window" = 独立 mpv 窗口（lc-1906 之前的原生窗口形态，完全不变）。
       老 config.json 无此键 → 默认 "app"（本版默认点播放就走软件内），不需要迁移脚本。 */
    #[serde(default = "default_player_open_mode")]
    pub player_open_mode: String,
    /// 播放器皮肤：强制锁定为 `"clear"`（透明悬浮）；
    /// 原 `uosc` / `glass` 已在设置页隐藏，老用户磁盘配置会在 `from_disk()` 与 `for_disk()` 中统一迁移为 `"clear"`。
    #[serde(default = "default_player_skin")]
    pub player_skin: String,
    /// [lc-2075] 玻璃模糊（modernz glass_blur）开关，默认 true（玻璃质感的一部分）。
    /// 该 shader 挂在 mpv 的 OUTPUT 上，会给渲染管线加一个全尺寸中间 pass；
    /// 个别显卡/驱动上这条呈现路径会整体偏色（外部用户反馈「画面发蓝」，
    /// 原生 uosc 皮肤不挂此 shader、无此现象，本机也无法复现）。关掉后
    /// modernz 不再挂载玻璃 shader，渲染路径与 uosc 皮肤完全一致。
    #[serde(default = "default_true")]
    pub player_glass_blur: bool,
    /// 是否在 mpv 播放器左下角显示「跳过片头 / 跳过片尾」悬浮按钮（默认 true）。
    /// 与 `portable_config/script-opts/smart_skip.conf` 的 `show_skip_button` 双向同步；
    /// 关闭后仅隐藏按钮，仍保留进度条高亮与自动跳过。
    #[serde(default = "default_true")]
    pub mpv_show_skip_button: bool,
    /// [lc-2320] NVIDIA RTX 视频增强：超分辨率（VSR）与 SDR→HDR，由显卡驱动在
    /// mpv 的 d3d11vpp 滤镜里完成（无需额外组件）。默认关（对非 RTX 机器无意义）。
    /// 真正落链的是 scripts/fntv_rtx.lua —— 这里只是它 script-opts 的镜像。
    #[serde(default)]
    pub rtx_vsr: bool,
    /// [lc-2320] RTX Video HDR（SDR 片源转 HDR；需系统 HDR 已开）。默认关。
    #[serde(default)]
    pub rtx_hdr: bool,
    /// [lc-2057] 调起播放器后自动隐藏主窗口，播放器关闭时再显示回来。
    /// 默认 false（保持原行为：主窗一直在）。
    ///
    /// 播放器关闭的判定：mpv 进程退出（进程消失）或 PotPlayer 窗口关闭，
    /// **不是**单集播完（eof 换下一集 / 整季连播都算还在播放）。
    #[serde(default)]
    pub hide_main_on_play: bool,

    /// [lc-2090] 更新提醒关闭（设置面板「通用」）：true = **完全停止检测更新**（启动自动
    /// 检查、12h 定时复查、设置面板手动「检查更新」全部停用）。关闭动作需二次确认
    /// （提示旧版本的问题不予处理）；重新打开开关即恢复检测。
    #[serde(default)]
    pub update_remind_off: bool,

    /// [lc-2190/lc-2191] 发现页 IPTV 直播源（自托管 iPTV 部署）：每项可为部署根地址
    /// （`http://192.168.1.10:1905`，自动补 `/interface.m3u`）或完整 M3U 地址
    /// （支持 `?relay=1/2`、`?profile=xxx`、密码路径）。空 = 使用内置**公共聚合源**
    /// （`iptv::DEFAULT_SOURCES`，不含任何个人服务器地址）。设置面板
    /// 「通用 → 发现页直播源」读写，最多 4 条。
    #[serde(default)]
    pub iptv_sources: Vec<String>,

    /// TVBox 直播源自定义 User-Agent 映射（归一化后的源 URL -> UA）。
    #[serde(default)]
    pub iptv_source_uas: std::collections::HashMap<String, String>,

    /* ── [lc-1907] mpv 窗口 owner 收编（实验开关）──
       true = mpv 独立窗口挂成主窗口的 owned window（跟随主窗口移动 + DWM 系统圆角）。
       **默认 false**：独立窗口模式保持 lc-1906 之前的原生形态（不挂 owner、不跟随），
       true 仅供实验；软件内播放（内嵌）走 player_embed_* 命令的独立路径，不看这个开关。 */
    #[serde(default)]
    pub mpv_window_owner: bool,

    /// 软件内一体播放开关（仅自带 mpv 非短剧片源生效）：
    /// true（默认）= 点播原位无缝交接为无边框圆角单窗（拖动原生流畅，点右上角 ✕ 原位退回主窗）；
    /// false = 保持原有独立 mpv 窗口形态（已显式保存 false 的老配置不受影响）。
    #[serde(default = "default_true")]
    pub player_integrated: bool,
    /// mpv 渲染画质档位："auto"（默认，按本机显卡/内存/CPU 自适应降级）|
    /// "low"（流畅兼容，老核显/低配）| "balanced"（均衡）| "quality"（高画质，中高端独显）。
    #[serde(default = "default_mpv_render_profile")]
    pub mpv_render_profile: String,
    /// AniBox NAS 增强服务（FPK v1.5.60+）连接开关与配置。
    /// `nas_service_auth_code` 内存中为明文，落盘时由 `for_disk` 经 `seal` AES-256-GCM 加密。
    #[serde(default)]
    pub nas_service_enabled: bool,
    #[serde(default)]
    pub nas_service_url: String,
    #[serde(default)]
    pub nas_service_auth_code: String,
    #[serde(default)]
    pub nas_service_instance_id: String,
    #[serde(default = "default_true")]
    pub nas_service_use_danmu: bool,
    #[serde(default = "default_true")]
    pub nas_service_use_iptv: bool,
    #[serde(default = "default_true")]
    pub nas_service_use_duanju: bool,
    #[serde(default = "default_true")]
    pub nas_service_use_skip: bool,
    #[serde(default = "default_true")]
    pub nas_service_auto_skip_intro: bool,
}

fn default_cache_limit_mb() -> u64 {
    2048
}

fn default_exit_mode() -> String {
    "ask".into()
}

fn default_launch_page() -> String {
    "home".into()
}

/// [lc-2247] 电影详情页版式默认值。
/// [lc-2293] 默认改为 editorial（双栏杂志风）：它是目前的正式版式（经典版仅作保留选项）。
/// 老 config.json 里显式存了 classic 的不受影响，与 lc-2220 改默认皮肤同口径。
fn default_movie_detail_style() -> String {
    "editorial".into()
}

/// 首页轮播样式默认值 = "spotlight"（放映厅：无框柔糊浅底画廊 + 物理弹簧切换）。
/// 已显式保存 "misty" 的老配置不受影响。
fn default_carousel_style() -> String {
    "spotlight".into()
}

/// 详情页版式默认值 = "polaris"（影院版式，剧集与电影共用）。
/// 已显式保存 "original" 的老配置不受影响。
fn default_detail_style() -> String {
    "polaris".into()
}

fn default_true() -> bool {
    true
}

/// [gamepad] 手柄总开关默认开启。独立成函数而不是复用 `default_true`，
/// 便于以后单独调整手柄默认值，也让 serde 属性自解释。
fn default_gamepad_enabled() -> bool {
    true
}

/// [bundle-mpv] 默认留空：真实路径在 `load()` 里由 `resolve_bundled_paths` 按
/// 「安装目录 resource_dir → exe 同级 → 开发仓库」顺序解析。写死开发机绝对路径
/// 会让安装包在用户机器上必然找不到 mpv/proxy。
pub fn default_mpv() -> String {
    String::new()
}

fn default_player_kind() -> String {
    "mpv".into()
}

/// [lc-1909] 播放打开方式默认「软件内播放」。
fn default_player_open_mode() -> String {
    "app".into()
}

/// 播放器皮肤强制锁定值：统一使用「透明悬浮」（clear），另两套（uosc / glass）隐藏且老配置自动迁移。
pub const PLAYER_SKIN_LOCKED: &str = "clear";

fn default_player_skin() -> String {
    PLAYER_SKIN_LOCKED.into()
}

fn default_proxy() -> String {
    String::new()
}

fn default_danmu_engine() -> String {
    "rust".into()
}

fn default_danmu_multi_platforms() -> Vec<String> {
    vec![
        "bilibili".into(),
        "tencent".into(),
        "youku".into(),
        "iqiyi".into(),
        "mango".into(),
        "migu".into(),
        "renren".into(),
    ]
}

fn default_danmu_multi_max_count() -> usize {
    50_000
}

fn default_mpv_render_profile() -> String {
    crate::mpv_profile::PROFILE_AUTO.into()
}

// [gamepad] 取值边界集中在这里：config 默认值、set_settings 的 clamp、gamepad 运行时共用。
pub const GAMEPAD_DEADZONE_MIN: f32 = 0.10;
pub const GAMEPAD_DEADZONE_MAX: f32 = 0.50;
pub const GAMEPAD_DIRECTION_THRESHOLD_MIN: f32 = 0.20;
pub const GAMEPAD_DIRECTION_THRESHOLD_MAX: f32 = 0.80;
pub const GAMEPAD_REPEAT_DELAY_MIN: u32 = 100;
pub const GAMEPAD_REPEAT_DELAY_MAX: u32 = 800;
pub const GAMEPAD_REPEAT_INTERVAL_MIN: u32 = 50;
pub const GAMEPAD_REPEAT_INTERVAL_MAX: u32 = 400;

fn default_gamepad_deadzone() -> f32 {
    0.30
}

fn default_gamepad_direction_threshold() -> f32 {
    0.40
}

fn default_gamepad_repeat_delay() -> u32 {
    320
}

fn default_gamepad_repeat_interval() -> u32 {
    130
}

// [ui-opacity] 界面/侧边栏透明度锁死 85（产品要求，滑块已移除）；不再保留可调范围。
pub const UI_OPACITY_LOCKED: u8 = 85;

fn default_ui_opacity() -> u8 {
    UI_OPACITY_LOCKED
}

impl Default for Config {
    fn default() -> Self {
        Config {
            server: String::new(),
            username: String::new(),
            token: String::new(),
            password: String::new(),
            access_code: String::new(),
            auto_login: false,
            mpv_path: default_mpv(),
            player_kind: default_player_kind(),
            potplayer_path: String::new(),
            proxy_path: default_proxy(),
            nas_proxy_enabled: false,
            cache_limit_mb: default_cache_limit_mb(),
            exit_mode: default_exit_mode(),
            perf_mode: false,
            carousel_logo: true,
            hd_stills_4k: false,
            movie_detail_style: default_movie_detail_style(),
            carousel_style: default_carousel_style(),
            detail_style: default_detail_style(),
            launch_page: default_launch_page(),
            bgm_token: String::new(),
            bgm_remember: true,
            bgm_username: String::new(),
            danmu_api_enabled: true,
            danmu_multi_aggregate: true,
            danmu_multi_platforms: default_danmu_multi_platforms(),
            danmu_multi_max_count: default_danmu_multi_max_count(),
            webrs_panel_enabled: false,
            danmu_api_base: String::new(),
            danmu_api_bases: Vec::new(),
            danmu_dd_app_id: String::new(),
            danmu_dd_app_secret: String::new(),
            // [lc-2353] 外部平台弹幕源：腾讯/爱奇艺默认开（能按番名搜），优酷默认关（只能按 vid）
            danmu_tencent_enabled: true,
            danmu_iqiyi_enabled: true,
            danmu_youku_enabled: false,
            pixiv_cookie: String::new(),
            pixiv_proxy: String::new(),
            sub_assrt_token: String::new(),
            sub_osub_key: String::new(),
            acg_user: String::new(),
            acg_pass: String::new(),
            subhd_email: String::new(),
            subhd_pass: String::new(),
            danmu_engine: default_danmu_engine(),
            feedback_aid: String::new(),
            log_debug: true,
            log_modules: std::collections::BTreeMap::new(),
            usage_stats_enabled: true,
            usage_stats_anon_id: String::new(),
            usage_stats_last_ping_day: String::new(),
            usage_stats_last_ping_ok: false,
            usage_stats_pending_days: Vec::new(),
            gamepad_enabled: default_gamepad_enabled(),
            gamepad_deadzone: default_gamepad_deadzone(),
            gamepad_direction_threshold: default_gamepad_direction_threshold(),
            gamepad_repeat_delay: default_gamepad_repeat_delay(),
            gamepad_repeat_interval: default_gamepad_repeat_interval(),
            ui_opacity: default_ui_opacity(),
            player_open_mode: default_player_open_mode(),
            player_skin: default_player_skin(),
            player_glass_blur: default_true(),
            mpv_show_skip_button: default_true(),
            rtx_vsr: false,
            rtx_hdr: false,
            hide_main_on_play: false,
            update_remind_off: false,
            iptv_sources: Vec::new(),
            iptv_source_uas: std::collections::HashMap::new(),
            mpv_window_owner: false,
            player_integrated: default_true(),
            mpv_render_profile: default_mpv_render_profile(),
            nas_service_enabled: false,
            nas_service_url: String::new(),
            nas_service_auth_code: String::new(),
            nas_service_instance_id: String::new(),
            nas_service_use_danmu: true,
            nas_service_use_iptv: true,
            nas_service_use_duanju: true,
            nas_service_use_skip: true,
            nas_service_auto_skip_intro: true,
        }
    }
}

fn config_path(app: &tauri::AppHandle) -> Result<std::path::PathBuf, String> {
    use tauri::Manager;
    let dir = app
        .path()
        .app_data_dir()
        .map_err(|e| format!("无法解析数据目录: {}", e))?;
    Ok(dir.join("config.json"))
}

/// [bundle-mpv] 随包运行时资源的查找根。
///
/// 打包态（NSIS，installMode=currentUser）资源被放在安装目录（= `resource_dir()`）：
///   `<安装目录>\third_party\fntv-mpv\mpv.exe`
///   `<安装目录>\third_party\proxy\proxy.exe`
/// 开发态没有复制资源，回落到仓库根的 `third_party/`（`src-tauri/..`）。
fn bundled_candidates(app: &tauri::AppHandle, rel: &str) -> Vec<std::path::PathBuf> {
    use tauri::Manager;
    let mut out: Vec<std::path::PathBuf> = Vec::new();
    // [lc-1833] dev 构建把仓库 third_party 提到**最前**：
    // tauri dev 的 resource_dir() 就是 target/debug，而打包/调试在 target/debug 下
    // 残留的整套 third_party 旧拷贝（旧 input.conf/旧 lua）会遮蔽仓库里正在改的
    // 脚本与菜单——表现为「播放器行为停留在旧版、新菜单不出现、面板写的 script-opts
    // 落进旧拷贝」。兼容自定义 CARGO_TARGET_DIR（如 C:\cargo-target\anibox\debug），
    // 用 cfg!(debug_assertions) 兜底判定；release 安装态仍按 resource_dir 优先。
    let manifest = std::path::PathBuf::from(env!("CARGO_MANIFEST_DIR"));
    let dev_build = cfg!(debug_assertions)
        || std::env::current_exe()
            .ok()
            .and_then(|e| e.parent().map(|d| d.to_path_buf()))
            .map(|d| d.starts_with(&manifest))
            .unwrap_or(false);
    if dev_build {
        out.push(manifest.join("..").join(rel));
    }
    if let Ok(dir) = app.path().resource_dir() {
        out.push(dir.join(rel));
        out.push(dir.join("resources").join(rel));
    }
    if let Ok(exe) = std::env::current_exe() {
        if let Some(dir) = exe.parent() {
            out.push(dir.join(rel));
            out.push(dir.join("resources").join(rel));
        }
    }
    // 开发态回落位（dev_build 时上面已插过同一路径，find 重复无妨）：
    // src-tauri/../third_party/...（以及 src-tauri/third_party/... 的兼容位）
    out.push(manifest.join("..").join(rel));
    out.push(manifest.join(rel));
    out
}

fn find_bundled(app: &tauri::AppHandle, rel: &str) -> Option<std::path::PathBuf> {
    bundled_candidates(app, rel)
        .into_iter()
        .find(|p| p.is_file())
}

/// 目录版 `find_bundled`（用于 portable_config 这种目录资源）。
fn find_bundled_dir(app: &tauri::AppHandle, rel: &str) -> Option<std::path::PathBuf> {
    bundled_candidates(app, rel)
        .into_iter()
        .find(|p| p.is_dir())
}

/// 文件版 `find_bundled`（third_party 下的单个二进制）。
fn find_bundled_file(app: &tauri::AppHandle, rel: &str) -> Option<std::path::PathBuf> {
    bundled_candidates(app, rel)
        .into_iter()
        .find(|p| p.is_file())
}

/// 随包只读 `portable_config` 目录（不经过 MSIX 可写重定向，供同步源与路径探测使用）。
pub fn bundled_mpv_portable_config_dir(app: &tauri::AppHandle) -> Option<std::path::PathBuf> {
    find_bundled_dir(app, "third_party/fntv-mpv/portable_config")
}

/// [lc-1822] 随包 mpv 的 portable_config 目录（设置面板写 script-opts 用；
/// 开发态指向 third_party，常规安装态指向资源目录；
/// MSIX / 商店版或只读安装目录下自动指向可写的 `<app_data_dir>/mpv-portable-config`）。
pub fn mpv_portable_config_dir(app: &tauri::AppHandle) -> Option<std::path::PathBuf> {
    let bundled = bundled_mpv_portable_config_dir(app)?;
    #[cfg(target_os = "windows")]
    {
        if let Some(writable) = crate::store_edition::active_writable_mpv_config_dir(app, &bundled) {
            return Some(writable);
        }
    }
    Some(bundled)
}

/// [lc-2195] mpv 的 CA 证书包（Mozilla CA bundle，随包 `resources/ca-bundle.crt`）。
///
/// 背景：随包 mpv 的 ffmpeg/OpenSSL 在 Windows 上找不到系统根证书，所有 HTTPS 源
/// （IPTV 的 relay/直链条目、在线影视）都会 `tls: error:0A000086 certificate verify failed`
/// → 表现为播放器黑屏。给 mpv 子进程注入 `SSL_CERT_FILE` 即可，**不关闭 TLS 校验**。
///
/// 解析顺序：资源目录根（安装态）→ 资源目录 `resources/` → `src-tauri/resources/`（开发态）。
pub fn ca_bundle_path(app: &tauri::AppHandle) -> Option<std::path::PathBuf> {
    use tauri::Manager;
    if let Ok(dir) = app.path().resource_dir() {
        for p in [
            dir.join("ca-bundle.crt"),
            dir.join("resources").join("ca-bundle.crt"),
        ] {
            if p.is_file() {
                return Some(p);
            }
        }
    }
    let dev = std::path::PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("resources")
        .join("ca-bundle.crt");
    if dev.is_file() {
        Some(dev)
    } else {
        None
    }
}

/// [lc-2078] 随包短剧核心（guoapp duanju_core.dll；开发态 third_party，安装态资源目录）。
pub fn duanju_core_path(app: &tauri::AppHandle) -> Option<std::path::PathBuf> {
    find_bundled_file(app, "third_party/duanju/duanju_core.dll")
}

/// [lc-2180] 随包短剧站源模块目录（guoapp v2 架构：站源为 JS 模块，宿主核心从
/// 数据目录 `modules/<id>/{manifest.json,main.js}` 加载。随包文件由
/// tools/fetch-duanju-core.py 拉到 third_party/duanju/modules/，staging 随包分发；
/// 运行时由 duanju::deploy_modules 按版本部署到数据目录）。
#[cfg_attr(feature = "store", allow(dead_code))]
pub fn duanju_modules_dir(app: &tauri::AppHandle) -> Option<std::path::PathBuf> {
    find_bundled_dir(app, "third_party/duanju/modules")
}


/// [lc-2002/lc-2003/lc-2178] 播放器皮肤切换（`uosc` 原生 / `glass` 液态玻璃 /
/// `clear` 透明悬浮）。
///
/// **三套 OSC 都随包留在 `portable_config/scripts/`，不搬任何文件** —— 每个脚本开头
/// 读 `script-opts/anibox_skin.conf` 的 `skin=uosc|glass|clear` 自行早退（见各脚本的
/// `[lc-2003] 皮肤门控`）。所以切换 = 重写这一份 conf，一次写入完成，既不会
/// 「搬一半失败导致两套叠加」，也不需要重启应用（下一次起播 mpv 重新加载脚本即生效）。
///
/// 早期版本用「把目录搬进 skins/_stash」实现，实测整目录 rename 会被句柄卡成
/// EPERM 且不报错，于是两套底栏叠在一起 —— 那条路已废弃。
pub fn apply_player_skin(app: &tauri::AppHandle, skin: &str) {
    let Some(base) = mpv_portable_config_dir(app) else {
        return;
    };
    let opts = base.join("script-opts");
    let _ = std::fs::create_dir_all(&opts);
    let want = skin_conf_value(skin);
    write_skin_conf(&opts, want);
    // 右键菜单入口随皮肤：uosc 用底栏「更多」，玻璃/透明皮肤用右键调起它的菜单插件。
    crate::libmpv::trace(&format!("[lc-2003] 播放器皮肤 = {want}（下一次起播生效）"));
}

/// 皮肤值归一：已隐藏 uosc 与 glass，任何入参一律强制锁定为 `clear`（透明悬浮）。
fn skin_conf_value(_skin: &str) -> &'static str {
    PLAYER_SKIN_LOCKED
}

/// [lc-2003] 写皮肤开关（幂等的单次覆盖写）。抽出来便于单测双向锚定。
fn write_skin_conf(opts: &std::path::Path, want: &str) {
    if let Err(e) = std::fs::write(opts.join("anibox_skin.conf"), format!("skin={want}\n")) {
        crate::libmpv::trace(&format!(
            "[lc-2003] 写入 anibox_skin.conf 失败（已由命令行 anibox_skin 兜底）: {e}"
        ));
    }
}


/// 从 `portable_config/script-opts/smart_skip.conf` 读取 `show_skip_button`（yes/no）。
/// 用于与用户在 mpv 播放器菜单内切换的开关保持双向同步。
pub fn read_smart_skip_show_button(app: &tauri::AppHandle) -> Option<bool> {
    let base = mpv_portable_config_dir(app)?;
    let path = base.join("script-opts").join("smart_skip.conf");
    let text = std::fs::read_to_string(path).ok()?;
    parse_smart_skip_show_button(&text)
}

/// 将 `show_skip_button=yes|no` 原地更新或追加至 `portable_config/script-opts/smart_skip.conf`。
pub fn write_smart_skip_show_button(app: &tauri::AppHandle, show: bool) {
    let Some(base) = mpv_portable_config_dir(app) else {
        return;
    };
    let opts_dir = base.join("script-opts");
    let _ = std::fs::create_dir_all(&opts_dir);
    let path = opts_dir.join("smart_skip.conf");
    let existing = std::fs::read_to_string(&path).unwrap_or_default();
    let updated = upsert_smart_skip_show_button(&existing, show);
    let _ = std::fs::write(&path, updated);
}

fn parse_smart_skip_show_button(content: &str) -> Option<bool> {
    for raw in content.lines() {
        let line = raw.trim();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        if let Some((k, v)) = line.split_once('=') {
            if k.trim() == "show_skip_button" {
                let val = v.trim();
                if val.eq_ignore_ascii_case("yes")
                    || val.eq_ignore_ascii_case("true")
                    || val == "1"
                {
                    return Some(true);
                }
                if val.eq_ignore_ascii_case("no")
                    || val.eq_ignore_ascii_case("false")
                    || val == "0"
                {
                    return Some(false);
                }
            }
        }
    }
    None
}

fn upsert_smart_skip_show_button(content: &str, show: bool) -> String {
    let target_line = format!("show_skip_button={}", if show { "yes" } else { "no" });
    let mut out: Vec<String> = Vec::new();
    let mut replaced = false;
    for raw in content.lines() {
        let trimmed = raw.trim();
        if !trimmed.starts_with('#') {
            if let Some((k, _)) = trimmed.split_once('=') {
                if k.trim() == "show_skip_button" {
                    if !replaced {
                        out.push(target_line.clone());
                        replaced = true;
                    }
                    continue;
                }
            }
        }
        out.push(raw.to_string());
    }
    if !replaced {
        out.push(target_line);
    }
    let mut res = out.join("\n");
    if !res.ends_with('\n') {
        res.push('\n');
    }
    res
}

fn path_is_file(p: &str) -> bool {
    !p.trim().is_empty() && std::path::Path::new(p).is_file()
}

/// 当前平台标签（纯函数口径，便于单测）。
#[allow(dead_code)]
fn current_os_tag() -> &'static str {
    if cfg!(target_os = "macos") {
        "macos"
    } else if cfg!(target_os = "linux") {
        "linux"
    } else if cfg!(target_os = "windows") {
        "windows"
    } else {
        "other"
    }
}

/// 非 Windows 平台 mpv 的候选安装路径（按优先级）。
///
/// 与参考项目 Fntv-Plus `src/main/handlers/plugins/media.ts::getMpvPlayerPath`
/// 的 macOS / Linux 候选列表保持一致。抽成纯函数便于单测。
pub fn mpv_candidates_for(os: &str) -> Vec<&'static str> {
    match os {
        // [lc-1794] Windows 常见安装位（安装包 / winget / scoop / chocolatey）
        "windows" => vec![
            "C:\\\\Program Files\\\\mpv\\\\mpv.exe",
            "C:\\\\Program Files (x86)\\\\mpv\\\\mpv.exe",
            "C:\\\\mpv\\\\mpv.exe",
        ],
        // Apple Silicon Homebrew → Intel Homebrew/手动安装 → .app 包
        "macos" => vec![
            "/opt/homebrew/bin/mpv",
            "/usr/local/bin/mpv",
            "/Applications/mpv.app/Contents/MacOS/mpv",
        ],
        // 发行版包管理器 → 手动编译 → Snap → 部分发行版 → 可选安装位
        "linux" => vec![
            "/usr/bin/mpv",
            "/usr/local/bin/mpv",
            "/snap/bin/mpv",
            "/usr/games/mpv",
            "/opt/mpv/bin/mpv",
        ],
        _ => Vec::new(),
    }
}

/// 在给定 PATH 串里查找可执行文件。`exists` 注入便于单测（不依赖真实文件系统）。
pub fn find_in_path_with<F>(path_env: &str, exe: &str, exists: F) -> Option<std::path::PathBuf>
where
    F: Fn(&std::path::Path) -> bool,
{
    for dir in std::env::split_paths(path_env) {
        let cand = dir.join(exe);
        if exists(&cand) {
            return Some(cand);
        }
    }
    None
}

/// 非 Windows：按「候选固定路径 → PATH 查找」定位系统 mpv。
#[allow(dead_code)]
fn find_system_mpv() -> Option<std::path::PathBuf> {
    for c in mpv_candidates_for(current_os_tag()) {
        let p = std::path::PathBuf::from(c);
        if p.is_file() {
            return Some(p);
        }
    }
    let path_env = std::env::var_os("PATH").unwrap_or_default();
    find_in_path_with(&path_env.to_string_lossy(), "mpv", |p| p.is_file())
}

/// 未找到 mpv 时给用户的明确提示（而不是静默失败/崩溃）。
pub fn mpv_missing_message() -> String {
    if cfg!(target_os = "macos") {
        "未找到 mpv，请先安装：macOS 执行 `brew install mpv`；或在「设置 → 播放器」里手动指定 mpv 路径".into()
    } else if cfg!(target_os = "linux") {
        "未找到 mpv，请先安装：Ubuntu/Debian 执行 `sudo apt install mpv`，Fedora 执行 `sudo dnf install mpv`；或在「设置 → 播放器」里手动指定 mpv 路径".into()
    } else {
        "未找到 mpv（third_party/fntv-mpv/mpv.exe），请在「设置 → 播放器」里手动指定 mpv 路径".into()
    }
}

/// 递归复制目录，**只补缺失文件，绝不覆盖已有文件**（避免冲掉用户自定义配置）。
/// 跳过缓存 / 日志 / 备份 / 播放记录等运行时状态。
#[allow(dead_code)]
fn copy_dir_missing(src: &std::path::Path, dst: &std::path::Path) {
    let Ok(entries) = std::fs::read_dir(src) else {
        return;
    };
    if std::fs::create_dir_all(dst).is_err() {
        return;
    }
    for ent in entries.flatten() {
        let name = ent.file_name();
        let name_s = name.to_string_lossy();
        // 运行时状态不复制
        if matches!(
            name_s.as_ref(),
            "cache" | "watch_later" | "files" | "scripts-backup" | "__pycache__"
        ) || name_s.ends_with(".log")
            || name_s.ends_with(".bak")
            || name_s == "bili_cookie.txt"
            || name_s == "bili_cookie_status.json"
            || name_s == "danmaku_source_cache.json"
            || name_s == "danmaku-history.json"
            || name_s == "recent.json"
            || name_s == "persistent_config.json"
            || name_s == "anibox-shaders.conf"
            || name_s == "anibox-subtitle.json"
        {
            continue;
        }
        let sp = ent.path();
        let dp = dst.join(&name);
        if sp.is_dir() {
            copy_dir_missing(&sp, &dp);
        } else if sp.is_file() && !dp.exists() {
            let _ = std::fs::copy(&sp, &dp);
        }
    }
}

/// 非 Windows：把随包的 `portable_config` 复制到用户 mpv 配置目录（`~/.config/mpv`）。
///
/// 为什么必须复制：Linux/macOS 用**系统 mpv**，其默认配置目录是 `~/.config/mpv`，
/// 不会读取安装目录里的 `portable_config`。参考项目 Fntv-Plus 也是同样的做法
/// （`mpvConfig.ts::checkAndCopyMpvConfig` → `~/.config/mpv`）。Windows 不需要
/// （便携配置就在 mpv.exe 同目录，mpv 自动生效）。
pub fn ensure_portable_config(app: &tauri::AppHandle, _cfg: &Config) {
    #[cfg(target_os = "windows")]
    {
        // MSIX / Store 版（C:\Program Files\WindowsApps\...）或只读 Program Files 目录下，
        // 同步一份可写副本到 <app_data_dir>/mpv-portable-config，确保 mpv 与设置面板均可正常写入。
        if let Some(src) = bundled_mpv_portable_config_dir(app) {
            crate::store_edition::ensure_writable_mpv_config(app, &src);
        }
    }
    #[cfg(not(target_os = "windows"))]
    {
        let Some(src) = find_bundled_dir(app, "third_party/fntv-mpv/portable_config") else {
            return;
        };
        let home = std::env::var_os("HOME")
            .map(std::path::PathBuf::from)
            .unwrap_or_else(|| std::path::PathBuf::from("/tmp"));
        let dst = home.join(".config").join("mpv");
        copy_dir_missing(&src, &dst);
    }
}

/// [bundle-mpv] 把空路径 / 失效路径（例如从开发机迁移来的 `D:/GitHub/AniBox/...`）
/// 解析到随包资源。已有的有效用户配置保持不变。
///
/// 必须在 `config::load()` 里执行：mpv / proxy 的所有使用点（player、mpv、
/// danmaku_shim、proxy 预热）都直接读 `cfg.mpv_path` / `cfg.proxy_path`，
/// 在入口归一化一次即可，无需改每个调用点。
///
/// 平台差异（照搬参考项目 Fntv-Plus）：
///   · Windows：随包 `third_party/fntv-mpv/mpv.exe`；
///   · Linux/macOS：包内若内置了 `third_party/fntv-mpv/mpv` 则用之，否则查找
///     **系统 mpv**（固定候选路径 → PATH）。
/// [lc-1794] 探测本机安装的 mpv：固定候选 → PATH 扫描。返回 None = 未找到。
pub(crate) fn detect_local_mpv() -> Option<String> {
    let tag = if cfg!(windows) { "windows" } else if cfg!(target_os = "macos") { "macos" } else { "linux" };
    for c in mpv_candidates_for(tag) {
        let p = std::path::Path::new(c);
        if p.is_file() {
            return Some(c.to_string());
        }
    }
    let exe = if cfg!(windows) { "mpv.exe" } else { "mpv" };
    if let Ok(path_var) = std::env::var("PATH") {
        for dir in std::env::split_paths(&path_var) {
            let p = dir.join(exe);
            if p.is_file() {
                return Some(p.to_string_lossy().into_owned());
            }
        }
    }
    None
}

pub fn resolve_bundled_paths(app: &tauri::AppHandle, cfg: &mut Config) {
    // [lc-1794] mpv 来源三态：
    //   player_kind=mpv-local → 本机 mpv（候选+PATH 探测；找不到回落随包并记警告）
    //   旧版残留的自定义 mpv_path（新版 UI 已无该入口）→ 重置随包 + 记日志（升级用户被锁
    //   在本机旧 mpv 的 bug 修复）；player_kind 本身不动，用户要本机就走 mpv-local。
    //   其余 → 随包。
    let bundled_mpv = find_bundled(app, "third_party/fntv-mpv/mpv.exe")
        .map(|p| p.to_string_lossy().into_owned());
    let local_kind = cfg.player_kind.trim().eq_ignore_ascii_case("mpv-local");
    if local_kind {
        // [lc-1798] 显式路径优先（设置面板「本机 mpv 路径」），空/失效再自动探测
        if path_is_file(&cfg.mpv_path) {
            crate::libmpv::trace(&format!(
                "[player] mpv 来源: 本机安装·自定义路径（{}）—— 兼容问题不在应用修复范围",
                cfg.mpv_path
            ));
        } else {
            match detect_local_mpv() {
                Some(p) => {
                    crate::libmpv::trace(&format!("[player] mpv 来源: 本机安装·自动检测（{p}）—— 兼容问题不在应用修复范围"));
                    cfg.mpv_path = p;
                }
                None => {
                    if let Some(b) = &bundled_mpv {
                        crate::libmpv::trace("[player] 未探测到本机 mpv，已回落随包版本");
                        cfg.mpv_path = b.clone();
                    }
                }
            }
        }
    } else {
        if path_is_file(&cfg.mpv_path)
            && bundled_mpv.as_deref() != Some(cfg.mpv_path.trim())
        {
            crate::libmpv::trace(&format!(
                "[player] 检测到旧版残留的自定义 mpv 路径（{}），已重置为随包版本；如需本机 mpv 请在 设置→播放器 选择「本机 mpv」",
                cfg.mpv_path
            ));
            cfg.mpv_path = String::new();
        }
        if !path_is_file(&cfg.mpv_path) {
            if let Some(p) = &bundled_mpv {
                crate::libmpv::trace(&format!("[player] mpv 来源: 随包（{}）", p));
                cfg.mpv_path = p.clone();
            }
        } else {
            crate::libmpv::trace(&format!("[player] mpv 来源: 随包（{}）", cfg.mpv_path));
        }
    }
    if !path_is_file(&cfg.mpv_path) {
        #[cfg(not(target_os = "windows"))]
        {
            if !path_is_file(&cfg.mpv_path) {
                if let Some(p) = find_bundled(app, "third_party/fntv-mpv/mpv") {
                    cfg.mpv_path = p.to_string_lossy().into_owned();
                }
            }
            if !path_is_file(&cfg.mpv_path) {
                if let Some(p) = find_system_mpv() {
                    cfg.mpv_path = p.to_string_lossy().into_owned();
                }
            }
        }
    }
    #[cfg(target_os = "windows")]
    let proxy_rel = "third_party/proxy/proxy.exe";
    #[cfg(not(target_os = "windows"))]
    let proxy_rel = "third_party/proxy/proxy";
    let bundled_proxy = find_bundled(app, proxy_rel).map(|p| p.to_string_lossy().into_owned());
    if let Some((next, stale)) = reconcile_bundled_proxy_path(&cfg.proxy_path, bundled_proxy.as_deref()) {
        if let Some(old) = stale {
            crate::libmpv::trace(&format!(
                "[proxy] 检测到旧版残留代理路径（{old}），已重置为当前随包版本（{next}）"
            ));
        }
        cfg.proxy_path = next;
    } else if !path_is_file(&cfg.proxy_path) {
        cfg.proxy_path.clear();
    }
}

/// 纯函数：将配置里的 `proxy_path` 收敛到当前安装目录随包版本（便于单测）。
///
/// 返回 `Some((新路径, 旧残留路径))` 表示应更新；`bundled` 不存在时返回 `None`。
/// Go 代理的接口与当前应用强绑定，重装或换装商店版后若继续沿用旧目录残留的 `proxy.exe`，
/// 会出现版本错配或代理不可达（与 `mpv_path` 收敛口径一致）。
fn reconcile_bundled_proxy_path(
    current: &str,
    bundled: Option<&str>,
) -> Option<(String, Option<String>)> {
    let b = bundled?.trim();
    if b.is_empty() {
        return None;
    }
    let cur = current.trim();
    if cur == b {
        return None;
    }
    let stale = (!cur.is_empty()).then(|| cur.to_string());
    Some((b.to_string(), stale))
}

pub async fn load(app: &tauri::AppHandle) -> Config {
    let mut cfg = load_raw(app).await;
    resolve_bundled_paths(app, &mut cfg);
    ensure_portable_config(app, &cfg);
    // 启动即把老用户磁盘上旧的 anibox_skin.conf（uosc/glass）同步改写为 skin=clear
    apply_player_skin(app, PLAYER_SKIN_LOCKED);
    if let Some(show) = read_smart_skip_show_button(app) {
        cfg.mpv_show_skip_button = show;
    }
    cfg
}

async fn load_raw(app: &tauri::AppHandle) -> Config {
    let Ok(p) = config_path(app) else {
        return Config::default();
    };
    let s = match tokio::fs::read_to_string(&p).await {
        Ok(s) => s,
        Err(_) => return Config::default(),
    };
    match serde_json::from_str::<Config>(&s) {
        Ok(c) => from_disk(c),
        Err(e) => {
            // [lc-1660] 解析失败不再静默丢配置：先把损坏文件备份，再回落默认。
            // 备份失败也不阻塞启动（下次 save 会覆盖），但至少尝试留痕。
            let ts = std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .map(|d| d.as_secs())
                .unwrap_or(0);
            let bak = p.with_file_name(format!("config.json.bak-{ts}"));
            match tokio::fs::rename(&p, &bak).await {
                Ok(_) => crate::libmpv::trace(&format!(
                    "[config] 解析失败（{e}），已备份为 {}",
                    bak.display()
                )),
                Err(be) => crate::libmpv::trace(&format!(
                    "[config] 解析失败（{e}），备份也失败（{be}），使用默认配置"
                )),
            }
            Config::default()
        }
    }
}

/// [lc-1660] 落盘净化：`bgm_remember = false` 时清空磁盘上的 token（内存副本不受影响）。
/// [访问码] 同时把 access_code 转成密文：内存里始终是明文（登录/会话重建直接用），
/// 只有写到磁盘的这一份加密。抽成纯函数便于单测。
fn for_disk(cfg: &Config) -> Config {
    let mut disk = cfg.clone();
    if !disk.bgm_remember {
        disk.bgm_token.clear();
    }
    disk.access_code = encrypt_access_code(&disk.access_code);
    disk.nas_service_auth_code = seal(&disk.nas_service_auth_code);
    disk.player_skin = PLAYER_SKIN_LOCKED.to_string();
    disk
}

/// 磁盘 → 内存：解密 access_code（旧明文原样保留），其余字段按现行锁定规则规整。
/// - [ui-opacity] 界面透明度锁死 85；
/// - 播放器皮肤强制迁移为 `clear`（无论老用户之前保存的是 `uosc` 还是 `glass`）。
fn from_disk(mut cfg: Config) -> Config {
    cfg.access_code = decrypt_access_code(&cfg.access_code);
    cfg.nas_service_auth_code = unseal(&cfg.nas_service_auth_code);
    cfg.ui_opacity = UI_OPACITY_LOCKED;
    cfg.player_skin = PLAYER_SKIN_LOCKED.to_string();
    cfg
}

pub async fn save(app: &tauri::AppHandle, cfg: &Config) -> Result<(), String> {
    let p = config_path(app)?;
    if let Some(parent) = p.parent() {
        tokio::fs::create_dir_all(parent)
            .await
            .map_err(|e| format!("创建数据目录失败: {}", e))?;
    }
    let s = serde_json::to_string_pretty(&for_disk(cfg)).map_err(|e| e.to_string())?;
    // [lc-1660] 原子写：先写同目录临时文件，再 rename 覆盖。rename 失败时旧文件保持完整。
    let tmp = p.with_extension("json.tmp");
    tokio::fs::write(&tmp, s)
        .await
        .map_err(|e| format!("写入临时配置失败: {}", e))?;
    tokio::fs::rename(&tmp, &p).await.map_err(|e| {
        let _ = std::fs::remove_file(&tmp);
        format!("替换配置文件失败: {}", e)
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn mpv_candidate_lists_match_reference_per_platform() {
        // 与参考项目 Fntv-Plus media.ts::getMpvPlayerPath 的候选顺序一致
        let mac = mpv_candidates_for("macos");
        assert_eq!(mac.first(), Some(&"/opt/homebrew/bin/mpv"));
        assert!(mac.contains(&"/usr/local/bin/mpv"));
        assert!(mac.contains(&"/Applications/mpv.app/Contents/MacOS/mpv"));

        let linux = mpv_candidates_for("linux");
        assert_eq!(linux.first(), Some(&"/usr/bin/mpv"));
        assert!(linux.contains(&"/usr/local/bin/mpv"));
        assert!(linux.contains(&"/snap/bin/mpv"));

        // Windows 不走候选列表（用随包 mpv.exe）
        assert!(!mpv_candidates_for("windows").is_empty());
    }

    #[test]
    fn find_in_path_picks_first_existing() {
        // 用 join_paths 生成平台正确的 PATH 分隔符（Windows ';' / Unix ':'）
        let a = std::path::PathBuf::from("/a");
        let b = std::path::PathBuf::from("/b");
        let c = std::path::PathBuf::from("/c");
        let env = std::env::join_paths([&a, &b, &c]).unwrap();

        // 模拟 PATH：只有 /b 目录里存在 mpv
        let hit = find_in_path_with(&env.to_string_lossy(), "mpv", |p| {
            p.parent() == Some(std::path::Path::new("/b"))
        });
        assert_eq!(hit, Some(b.join("mpv")));

        // 全不存在 → None
        let none = find_in_path_with(&env.to_string_lossy(), "mpv", |_| false);
        assert!(none.is_none());
    }

    #[test]
    fn player_fields_have_backward_compatible_defaults() {
        // 老 config.json 没有播放器键 → 默认自带 mpv、PotPlayer 路径为空（自动探测）
        let c: Config = serde_json::from_str("{}").unwrap();
        assert_eq!(c.player_kind, "mpv", "默认播放器必须是自带 mpv");
        assert_eq!(c.potplayer_path, "");

        // 显式选择 PotPlayer 可被解析
        let c2: Config =
            serde_json::from_str(r#"{"player_kind":"potplayer","potplayer_path":"C:\\P\\PotPlayerMini64.exe"}"#)
                .unwrap();
        assert_eq!(c2.player_kind, "potplayer");
        assert_eq!(c2.potplayer_path, r"C:\P\PotPlayerMini64.exe");
    }

    #[test]
    fn default_true_is_true() {
        assert!(default_true());
    }

    #[test]
    fn new_fields_have_safe_defaults() {
        let c: Config = serde_json::from_str("{}").unwrap();
        assert!(c.bgm_remember, "缺省应记住账号");
        assert_eq!(c.bgm_username, "");
        assert_eq!(c.bgm_token, "");
        // [访问码] 老 config.json 无该键 → 默认空（服务器未开启门禁）
        assert_eq!(c.access_code, "");
    }

    #[test]
    fn log_settings_have_safe_defaults() {
        // 老 config.json 没有日志键 → debug 默认开、组件表为空（= 全开）
        let c: Config = serde_json::from_str("{}").unwrap();
        assert!(c.log_debug, "调试日志默认开启（保持原有行为）");
        assert!(c.log_modules.is_empty(), "缺省组件表为空 = 全开");

        // 显式关闭与组件过滤可被解析
        let c2: Config =
            serde_json::from_str(r#"{"log_debug":false,"log_modules":{"mpv":false}}"#).unwrap();
        assert!(!c2.log_debug);
        assert_eq!(c2.log_modules.get("mpv"), Some(&false));
    }

    #[test]
    fn usage_stats_defaults_to_on() {
        // 旧项目 statsEnabled 默认 true（statsEnabled !== false）
        let c: Config = serde_json::from_str("{}").unwrap();
        assert!(c.usage_stats_enabled, "匿名统计默认开启");
        let c2: Config = serde_json::from_str(r#"{"usage_stats_enabled":false}"#).unwrap();
        assert!(!c2.usage_stats_enabled);
        // [lc-1663] 运行态字段默认空
        assert!(c2.usage_stats_anon_id.is_empty());
        assert!(c2.usage_stats_last_ping_day.is_empty());
        assert!(!c2.usage_stats_last_ping_ok);
        assert!(c2.usage_stats_pending_days.is_empty());
    }

    #[test]
    fn gamepad_fields_have_safe_defaults() {
        // 老 config.json 没有手柄键 → 默认开启 + 契约默认值（不需要迁移）
        let c: Config = serde_json::from_str("{}").unwrap();
        assert!(c.gamepad_enabled, "手柄默认开启");
        assert_eq!(c.gamepad_deadzone, 0.30);
        assert_eq!(c.gamepad_direction_threshold, 0.40);
        assert_eq!(c.gamepad_repeat_delay, 320);
        assert_eq!(c.gamepad_repeat_interval, 130);

        // 显式值可被解析
        let c2: Config = serde_json::from_str(
            r#"{"gamepad_enabled":true,"gamepad_deadzone":0.25,"gamepad_direction_threshold":0.5,"gamepad_repeat_delay":200,"gamepad_repeat_interval":100}"#,
        )
        .unwrap();
        assert!(c2.gamepad_enabled);
        assert_eq!(c2.gamepad_deadzone, 0.25);
        assert_eq!(c2.gamepad_direction_threshold, 0.5);
        assert_eq!(c2.gamepad_repeat_delay, 200);
        assert_eq!(c2.gamepad_repeat_interval, 100);
    }

    #[test]
    fn ui_opacity_has_safe_default() {
        // 老 config.json 没有 ui_opacity → 默认 85（不需要迁移）
        let c: Config = serde_json::from_str("{}").unwrap();
        assert_eq!(c.ui_opacity, 85);
        // 显式值可被解析
        let c2: Config = serde_json::from_str(r#"{"ui_opacity":75}"#).unwrap();
        assert_eq!(c2.ui_opacity, 75);
    }

    #[test]
    fn iptv_sources_default_to_empty() {
        // [lc-2190] 老 config.json 没有 iptv_sources → 空 = 用内置默认源（不需要迁移）
        let c: Config = serde_json::from_str("{}").unwrap();
        assert!(c.iptv_sources.is_empty());
        let c2: Config = serde_json::from_str(
            r#"{"iptv_sources":["http://h:1905/interface.m3u","http://h2/txt"]}"#,
        )
        .unwrap();
        assert_eq!(c2.iptv_sources.len(), 2);
    }

    #[test]
    fn ui_opacity_locked_to_85_on_load() {
        // [产品要求] 磁盘里残留的旧值（60/100）在加载时一律规整为 85。
        let c: Config = serde_json::from_str(r#"{"ui_opacity":60}"#).unwrap();
        assert_eq!(from_disk(c).ui_opacity, UI_OPACITY_LOCKED);
        let c: Config = serde_json::from_str(r#"{"ui_opacity":100}"#).unwrap();
        assert_eq!(from_disk(c).ui_opacity, UI_OPACITY_LOCKED);
        assert_eq!(UI_OPACITY_LOCKED, 85);
    }

    #[test]
    fn for_disk_keeps_token_when_remembering() {
        let mut c = Config::default();
        c.bgm_token = "tok".into();
        c.bgm_remember = true;
        assert_eq!(for_disk(&c).bgm_token, "tok");
    }

    #[test]
    fn for_disk_clears_token_when_not_remembering() {
        let mut c = Config::default();
        c.bgm_token = "tok".into();
        c.bgm_remember = false;
        let disk = for_disk(&c);
        assert_eq!(disk.bgm_token, "");
        // 内存副本（入参）不被修改
        assert_eq!(c.bgm_token, "tok");
        // 其它账号字段保留
        c.bgm_username = "alice".into();
        assert_eq!(for_disk(&c).bgm_username, "alice");
    }

    // ───────────────────────── [访问码] 加解密 ─────────────────────────

    #[test]
    fn access_code_encrypt_decrypt_roundtrip() {
        for plain in ["1234", "a-b_c 中文 访问码", "x"] {
            let enc = encrypt_access_code(plain);
            assert!(enc.starts_with("enc:v1:"), "密文必须带版本前缀");
            assert_ne!(enc, plain, "密文不能等于明文");
            assert_eq!(decrypt_access_code(&enc), plain, "解密必须还原明文");
        }
    }

    #[test]
    fn access_code_encryption_uses_random_nonce() {
        // 同一明文两次加密结果应不同（随机 nonce），但都能解回同一明文
        let a = encrypt_access_code("same-code");
        let b = encrypt_access_code("same-code");
        assert_ne!(a, b, "随机 nonce 应让密文每次不同");
        assert_eq!(decrypt_access_code(&a), "same-code");
        assert_eq!(decrypt_access_code(&b), "same-code");
    }

    #[test]
    fn access_code_legacy_plaintext_is_passed_through() {
        // 旧 config.json 的明文访问码：读取时原样返回（兼容），不被当成密文
        assert_eq!(decrypt_access_code("legacy-plain-123"), "legacy-plain-123");
        assert!(!is_encrypted_access_code("legacy-plain-123"));
        // 且下一次落盘会被加密
        let mut c = Config::default();
        c.access_code = "legacy-plain-123".into();
        let disk = for_disk(&c);
        assert!(is_encrypted_access_code(&disk.access_code));
        assert_eq!(decrypt_access_code(&disk.access_code), "legacy-plain-123");
        // 内存副本保持明文
        assert_eq!(c.access_code, "legacy-plain-123");
    }

    #[test]
    fn access_code_empty_stays_empty() {
        assert_eq!(encrypt_access_code(""), "");
        assert_eq!(decrypt_access_code(""), "");
        let disk = for_disk(&Config::default());
        assert_eq!(disk.access_code, "", "空访问码落盘仍为空串");
    }

    #[test]
    fn access_code_corrupt_ciphertext_yields_empty() {
        use base64::Engine as _;
        // 损坏的密文不能让配置读取崩溃，返回空串（旧项目 decryptSafe 语义）
        assert_eq!(decrypt_access_code("enc:v1:not-base64!!"), "");
        assert_eq!(decrypt_access_code("enc:v1:"), "");
        // 合法 base64 但长度不足 / 认证失败
        let short = format!("enc:v1:{}", base64::engine::general_purpose::STANDARD.encode([0u8; 8]));
        assert_eq!(decrypt_access_code(&short), "");
        let tampered = {
            let mut enc = encrypt_access_code("secret").into_bytes();
            let last = enc.len() - 1;
            enc[last] = if enc[last] == b'A' { b'B' } else { b'A' };
            String::from_utf8(enc).unwrap()
        };
        assert_eq!(decrypt_access_code(&tampered), "", "GCM 认证应拒绝篡改密文");
    }

    #[test]
    fn access_code_is_encrypted_in_serialized_disk_config() {
        // 端到端：内存明文 → for_disk → JSON 序列化 → 反序列化 → from_disk 还原明文
        let mut c = Config::default();
        c.access_code = "9876".into();
        let json = serde_json::to_string(&for_disk(&c)).unwrap();
        assert!(!json.contains("9876"), "落盘 JSON 不得包含访问码明文");
        let parsed: Config = serde_json::from_str(&json).unwrap();
        assert!(is_encrypted_access_code(&parsed.access_code));
        assert_eq!(from_disk(parsed).access_code, "9876");
    }

    #[test]
    fn access_code_already_encrypted_is_not_double_encrypted() {
        let once = encrypt_access_code("1234");
        assert_eq!(encrypt_access_code(&once), once, "重复加密应保持幂等");
    }

    /// [lc-2003] 皮肤切换 = 重写一份 conf（脚本都留着、各自门控早退）。
    /// 双向断言：写 glass / clear 后 conf 必须对应；写 uosc 后必须翻回来。
    #[test]
    fn skin_conf_switch_is_single_write() {
        let tmp = std::env::temp_dir().join(format!("anibox-skin-{}", std::process::id()));
        let opts = tmp.join("script-opts");
        std::fs::create_dir_all(&opts).unwrap();
        let conf = opts.join("anibox_skin.conf");

        write_skin_conf(&opts, "glass");
        assert_eq!(std::fs::read_to_string(&conf).unwrap().trim(), "skin=glass");

        // 幂等：重复写同一套不产生重复内容
        write_skin_conf(&opts, "glass");
        assert_eq!(std::fs::read_to_string(&conf).unwrap(), "skin=glass
");

        // [lc-2178] 透明悬浮也是独立皮肤值，不能被归一成 uosc
        write_skin_conf(&opts, "clear");
        assert_eq!(std::fs::read_to_string(&conf).unwrap().trim(), "skin=clear");

        write_skin_conf(&opts, "uosc");
        assert_eq!(std::fs::read_to_string(&conf).unwrap().trim(), "skin=uosc");

        let _ = std::fs::remove_dir_all(&tmp);
    }

    /// [lc-2220] 默认皮肤 = 透明悬浮（clear）。
    #[test]
    fn default_player_skin_is_clear() {
        assert_eq!(default_player_skin(), "clear");
    }

    /// [lc-2293] 默认电影详情页版式 = 杂志风（editorial）。
    #[test]
    fn default_movie_detail_style_is_editorial() {
        assert_eq!(default_movie_detail_style(), "editorial");
    }

    /// 默认首页轮播样式 = spotlight（放映厅）。
    #[test]
    fn default_carousel_style_is_spotlight() {
        assert_eq!(default_carousel_style(), "spotlight");
    }

    /// 默认详情页版式 = polaris（影院）。
    #[test]
    fn default_detail_style_is_polaris() {
        assert_eq!(default_detail_style(), "polaris");
    }

    /// 缺省 carouselStyle 键时反序列化为默认 spotlight，显式指定 misty 则保持不变。
    #[test]
    fn carousel_style_defaults_when_missing() {
        let cfg: Config = serde_json::from_str("{}").expect("空对象应能反序列化");
        assert_eq!(cfg.carousel_style, "spotlight");
        let kept: Config =
            serde_json::from_str(r#"{"carousel_style":"misty"}"#).expect("应保留显式旧值");
        assert_eq!(kept.carousel_style, "misty");
    }

    /// 缺省 detailStyle 键时反序列化为默认 polaris，显式指定 original 则保持不变。
    #[test]
    fn detail_style_defaults_when_missing() {
        let cfg: Config = serde_json::from_str("{}").expect("空对象应能反序列化");
        assert_eq!(cfg.detail_style, "polaris");
        let kept: Config =
            serde_json::from_str(r#"{"detail_style":"original"}"#).expect("应保留显式旧值");
        assert_eq!(kept.detail_style, "original");
    }

    /// 缺省 player_integrated 键时反序列化为默认 true（软件内一体），显式指定 false 则保持不变。
    #[test]
    fn player_integrated_defaults_to_true_when_missing() {
        assert!(Config::default().player_integrated);
        let cfg: Config = serde_json::from_str("{}").expect("空对象应能反序列化");
        assert!(cfg.player_integrated);
        let kept: Config =
            serde_json::from_str(r#"{"player_integrated":false}"#).expect("应保留显式旧值");
        assert!(!kept.player_integrated);
    }

    /// 皮肤值归一：已隐藏 uosc 与 glass，任何皮肤入参一律锁定为 clear。
    #[test]
    fn skin_conf_value_locks_to_clear() {
        assert_eq!(skin_conf_value("glass"), "clear");
        assert_eq!(skin_conf_value("clear"), "clear");
        assert_eq!(skin_conf_value("uosc"), "clear");
        assert_eq!(skin_conf_value("bogus"), "clear");
    }

    /// 老用户磁盘配置无论是 uosc / glass / 缺省，读盘与落盘一律强制迁移为 clear。
    #[test]
    fn player_skin_migrates_legacy_values_to_clear_on_load() {
        for legacy in ["uosc", "glass", "clear", "unknown"] {
            let mut c = Config::default();
            c.player_skin = legacy.to_string();
            let loaded = from_disk(c);
            assert_eq!(loaded.player_skin, PLAYER_SKIN_LOCKED);
            assert_eq!(for_disk(&loaded).player_skin, PLAYER_SKIN_LOCKED);
        }
        let raw: Config = serde_json::from_str(r#"{"player_skin":"uosc"}"#).expect("应能反序列化");
        assert_eq!(from_disk(raw).player_skin, "clear");
    }

    #[test]
    fn reconcile_bundled_proxy_path_replaces_stale_install_dir() {
        let bundled = r"D:\WindowsApps\YDMY007.AniBoxPlayer_4.6.0.0\third_party\proxy\proxy.exe";
        let stale = r"D:\AnZhusng\AniBox\third_party\proxy\proxy.exe";

        assert_eq!(
            reconcile_bundled_proxy_path(stale, Some(bundled)),
            Some((bundled.to_string(), Some(stale.to_string())))
        );
        assert_eq!(
            reconcile_bundled_proxy_path("", Some(bundled)),
            Some((bundled.to_string(), None))
        );
        assert_eq!(reconcile_bundled_proxy_path(bundled, Some(bundled)), None);
        assert_eq!(reconcile_bundled_proxy_path(stale, None), None);
    }

    #[test]
    fn smart_skip_show_button_roundtrip_preserves_other_keys() {
        let raw = "manual_skip_lead=5\nshow_skip_button=yes\nenabled=yes\n";
        assert_eq!(parse_smart_skip_show_button(raw), Some(true));

        let off = upsert_smart_skip_show_button(raw, false);
        assert_eq!(parse_smart_skip_show_button(&off), Some(false));
        assert!(off.contains("manual_skip_lead=5"));
        assert!(off.contains("enabled=yes"));

        let appended = upsert_smart_skip_show_button("manual_skip_lead=5\n", false);
        assert_eq!(parse_smart_skip_show_button(&appended), Some(false));
        assert!(appended.contains("manual_skip_lead=5"));
    }
}
