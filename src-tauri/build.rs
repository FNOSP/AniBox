//! 构建脚本：统一加载并编译期密封所有本地构建凭据（**绝不入库，绝不以裸明文写进 .rdata**）。
//!
//! 1. 从环境变量或 `<repo>/secrets/*.local`（均在 `.gitignore` 中）采集：
//!    - 自建镜像准入密钥：`FNTV_TMDB_SECRET` / `FNTV_BGM_SECRET` / `FNTV_GH_SECRET`
//!    - 飞牛网关签名材料：`ANIBOX_FN_AUTHX_KEY` / `ANIBOX_FN_AUTHX_SECRET`
//!    - OpenSubtitles 共享 key：`ANIBOX_OPENSUB_KEY`
//!    - 网盘开放平台凭据：115 / 百度 / 123 共 6 项
//! 2. 使用每次编译独立随机熵源对每项值执行「随机字节置换 + 滚动密钥流混洗 + 双分片异或拆表」，
//!    生成 `${OUT_DIR}/sealed_secrets.rs` 供 `src/secret_vault.rs` 按需解封；
//!    不再通过 `cargo:rustc-env` 输出任何敏感凭据明文，彻底杜绝 `strings anibox.exe` 提取明文。
//! 3. 第三方 fork 未携带 `secrets/*.local` 与构建环境变量时，对应槽位生成空表，客户端自动走
//!    官方直连或静默关闭自托管服务，无法蹭用官方自建镜像。

use std::fmt::Write as _;
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};

/// 允许在 `secrets/fn-authx.local` 中出现的键名 → 目标规范名。
const AUTHX_KEYS: &[(&str, &str)] = &[
    ("KEY", "ANIBOX_FN_AUTHX_KEY"),
    ("ANIBOX_FN_AUTHX_KEY", "ANIBOX_FN_AUTHX_KEY"),
    ("SECRET", "ANIBOX_FN_AUTHX_SECRET"),
    ("ANIBOX_FN_AUTHX_SECRET", "ANIBOX_FN_AUTHX_SECRET"),
];

/// 网盘开放平台应用凭据（源键名 → 目标规范名）。
const CLOUD_APP_KEYS: &[(&str, &str)] = &[
    ("DRIVE115_CLIENT_ID", "ANIBOX_115_CLIENT_ID"),
    ("DRIVE115_CLIENT_SECRET", "ANIBOX_115_CLIENT_SECRET"),
    ("BAIDU_APP_ID", "ANIBOX_BAIDU_APP_ID"),
    ("BAIDU_APP_SECRET", "ANIBOX_BAIDU_APP_SECRET"),
    ("CLOUD123_CLIENT_ID", "ANIBOX_123_CLIENT_ID"),
    ("CLOUD123_CLIENT_SECRET", "ANIBOX_123_CLIENT_SECRET"),
];

const ALL_ENV_VARS: &[&str] = &[
    "FNTV_TMDB_SECRET",
    "FNTV_BGM_SECRET",
    "FNTV_GH_SECRET",
    "ANIBOX_FN_AUTHX_KEY",
    "ANIBOX_FN_AUTHX_SECRET",
    "ANIBOX_OPENSUB_KEY",
    "ANIBOX_115_CLIENT_ID",
    "ANIBOX_115_CLIENT_SECRET",
    "ANIBOX_BAIDU_APP_ID",
    "ANIBOX_BAIDU_APP_SECRET",
    "ANIBOX_123_CLIENT_ID",
    "ANIBOX_123_CLIENT_SECRET",
];

fn main() {
    emit_sealed_secrets();
    emit_common_controls_dependency();
    emit_build_epoch();
    tauri_build::build()
}

/// 注入本次构建的 UNIX 秒（`ANIBOX_BUILD_EPOCH`，非敏感元数据）。
fn emit_build_epoch() {
    let secs = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    println!("cargo:rustc-env=ANIBOX_BUILD_EPOCH={secs}");
}

/// [lc-1749] 给链接器补 Common-Controls v6 清单依赖（Windows/MSVC）。
fn emit_common_controls_dependency() {
    let target_os = std::env::var("CARGO_CFG_TARGET_OS").unwrap_or_default();
    let target_env = std::env::var("CARGO_CFG_TARGET_ENV").unwrap_or_default();
    if target_os != "windows" || target_env != "msvc" {
        return;
    }
    println!(
        "cargo:rustc-link-arg=/MANIFESTDEPENDENCY:type='win32' \
         name='Microsoft.Windows.Common-Controls' version='6.0.0.0' \
         publicKeyToken='6595b64144ccf1df' language='*' processorArchitecture='*'"
    );
}

fn repo_root() -> PathBuf {
    let manifest = PathBuf::from(std::env::var("CARGO_MANIFEST_DIR").unwrap_or_default());
    manifest.parent().map(Path::to_path_buf).unwrap_or(manifest)
}

fn watch_if_exists(p: &Path) {
    if p.exists() {
        println!("cargo:rerun-if-changed={}", p.display());
    }
}

fn read_env_trimmed(name: &str) -> Option<String> {
    std::env::var(name)
        .ok()
        .map(|v| v.trim().to_string())
        .filter(|v| !v.is_empty())
}

/// 从单值或 `KEY=value` 混合文件解析目标密钥（严格保留 base64 尾部的 `=`）。
fn read_mirror_secret_file(path: &Path, key_name: &str) -> Option<String> {
    let raw = std::fs::read_to_string(path).ok()?;
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    // 优先匹配显式 `KEY=value` 行（如 tmdb-mirror / gh-mirror）
    for line in trimmed.lines() {
        let l = line.trim();
        if l.is_empty() || l.starts_with('#') {
            continue;
        }
        if let Some((k, v)) = l.split_once('=') {
            if k.trim().eq_ignore_ascii_case(key_name) {
                let val = v.trim().trim_matches('"').trim_matches('\'').trim();
                if !val.is_empty() {
                    return Some(val.to_string());
                }
            }
        }
    }
    // 单行裸值（如 bgm-mirror/.secret.local，Base64 结尾含 '=' 但不含 `KEY=` 前缀）
    if !trimmed.contains('\n') && !trimmed.contains('\r') {
        let looks_like_kv = trimmed
            .split_once('=')
            .map(|(k, _)| {
                let kt = k.trim();
                !kt.is_empty()
                    && kt
                        .bytes()
                        .all(|b| b.is_ascii_uppercase() || b.is_ascii_digit() || b == b'_')
            })
            .unwrap_or(false);
        if !looks_like_kv {
            return Some(trimmed.to_string());
        }
    }
    None
}

fn resolve_mirror_secret(repo: &Path, env_name: &str, candidates: &[&str]) -> Option<String> {
    for rel in candidates {
        let p = repo.join(rel);
        watch_if_exists(&p);
    }
    if let Some(v) = read_env_trimmed(env_name) {
        return Some(v);
    }
    for rel in candidates {
        let p = repo.join(rel);
        if let Some(v) = read_mirror_secret_file(&p, env_name) {
            return Some(v);
        }
    }
    None
}

/// 解析 `KEY=value` 行；忽略空行与 `#` 注释；值两侧引号会被去掉。
fn parse_kv_file(body: &str, allowed: &[(&str, &str)]) -> Vec<(String, String)> {
    let mut out = Vec::new();
    for raw in body.lines() {
        let line = raw.trim();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        let Some((k, v)) = line.split_once('=') else {
            continue;
        };
        let k = k.trim();
        if let Some((_, canonical)) = allowed
            .iter()
            .find(|(alias, _)| alias.eq_ignore_ascii_case(k))
        {
            let v = v.trim().trim_matches('"').trim_matches('\'').trim();
            if !v.is_empty() {
                out.push(((*canonical).to_string(), v.to_string()));
            }
        }
    }
    out
}

fn load_authx(repo: &Path) -> (Option<String>, Option<String>) {
    let secrets_dir = repo.join("secrets");
    let file = secrets_dir.join("fn-authx.local");
    watch_if_exists(&secrets_dir);
    watch_if_exists(&file);

    let parsed = std::fs::read_to_string(&file)
        .ok()
        .map(|b| parse_kv_file(&b, AUTHX_KEYS));

    let get = |canonical: &str| -> Option<String> {
        parsed
            .as_ref()
            .and_then(|m| m.iter().find(|(k, _)| k == canonical).map(|(_, v)| v.clone()))
            .or_else(|| read_env_trimmed(canonical))
    };

    let key = get("ANIBOX_FN_AUTHX_KEY");
    let secret = get("ANIBOX_FN_AUTHX_SECRET");
    if key.is_none() {
        println!(
            "cargo:warning=未注入 ANIBOX_FN_AUTHX_KEY（secrets/fn-authx.local 缺失或缺该字段）：\
             飞牛签名相关功能（NAS 字幕搜索/下载）将降级为未签名请求"
        );
    }
    if secret.is_none() {
        println!(
            "cargo:warning=未注入 ANIBOX_FN_AUTHX_SECRET（secrets/fn-authx.local 缺失或缺该字段）：\
             飞牛签名相关功能（NAS 字幕搜索/下载）将降级为未签名请求"
        );
    }
    if key.is_none() && secret.is_none() {
        println!(
            "cargo:warning=未注入飞牛签名材料（secrets/fn-authx.local 不存在或为空），\
             相关功能将不可用；配置方法见 docs/SECURITY-notes.md"
        );
    }
    (key, secret)
}

fn load_opensub(repo: &Path) -> Option<String> {
    let file = repo.join("secrets").join("opensubtitles.local");
    watch_if_exists(&file);
    let val = std::fs::read_to_string(&file)
        .ok()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .or_else(|| read_env_trimmed("ANIBOX_OPENSUB_KEY"));
    if val.is_none() {
        println!(
            "cargo:warning=未注入 ANIBOX_OPENSUB_KEY（secrets/opensubtitles.local 缺失）：\
             OpenSubtitles 字幕源将不可用（可选功能，其余源不受影响）"
        );
    }
    val
}

fn load_cloud_apps(repo: &Path) -> [Option<String>; 6] {
    let file = repo.join("secrets").join("cloud-apps.local");
    watch_if_exists(&file);
    let parsed = std::fs::read_to_string(&file)
        .ok()
        .map(|b| parse_kv_file(&b, CLOUD_APP_KEYS));

    let mut missing: Vec<&str> = Vec::new();
    let mut vals: Vec<Option<String>> = Vec::with_capacity(CLOUD_APP_KEYS.len());
    for (src_key, canonical) in CLOUD_APP_KEYS {
        let v = parsed
            .as_ref()
            .and_then(|m| m.iter().find(|(k, _)| k == canonical).map(|(_, v)| v.clone()))
            .or_else(|| read_env_trimmed(canonical));
        if v.is_none() {
            missing.push(src_key);
        }
        vals.push(v);
    }
    if !missing.is_empty() {
        println!(
            "cargo:warning=未注入网盘开放平台凭据 {:?}（secrets/cloud-apps.local 缺失或缺该字段）：\
             对应网盘将无法登录（阿里/夸克不受影响）",
            missing
        );
    }
    vals.try_into().expect("6 cloud slots")
}

// ── SplitMix64 + 编译期密封编码（与 secret_vault.rs 逐位对齐）──────────────

struct SplitMix64(u64);

impl SplitMix64 {
    fn from_entropy(salt: u64, out_dir: &str) -> Self {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_nanos() as u64 ^ ((d.as_nanos() >> 64) as u64))
            .unwrap_or(0xA5A5_5A5A_1357_2468);
        let pid = std::process::id() as u64;
        let mut h = nanos ^ pid.wrapping_mul(0x9E37_79B9_7F4A_7C15) ^ salt.wrapping_mul(0xBF58_476D_1CE4_E5B9);
        for b in out_dir.as_bytes() {
            h = h.wrapping_mul(0x100_0000_01B3) ^ (*b as u64);
        }
        if h == 0 {
            h = 0xD1B5_4A32_D192_ED03;
        }
        Self(h)
    }

    fn next_u64(&mut self) -> u64 {
        self.0 = self.0.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut z = self.0;
        z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        z ^ (z >> 31)
    }

    fn next_u8(&mut self) -> u8 {
        (self.next_u64() & 0xFF) as u8
    }
}

fn derive_byte(seed: u64, orig_idx: usize, m: u8) -> u8 {
    let mut x = seed
        ^ (orig_idx as u64).wrapping_mul(0x9E37_79B9_7F4A_7C15)
        ^ (m as u64).wrapping_mul(0xBF58_476D_1CE4_E5B9);
    x ^= x >> 30;
    x = x.wrapping_mul(0xBF58_476D_1CE4_E5B9);
    x ^= x >> 27;
    x = x.wrapping_mul(0x94D0_49BB_1331_11EB);
    ((x ^ (x >> 31)) & 0xFF) as u8
}

fn write_slot_code(out: &mut String, idx: usize, secret: Option<&str>, rng: &mut SplitMix64) {
    let Some(plain_str) = secret.map(str::trim).filter(|s| !s.is_empty()) else {
        let _ = writeln!(
            out,
            "pub(crate) const SLOT_{idx:02}: SealedSlot = SealedSlot {{ seed: 0, perm: &[], part_a: &[], part_b: &[], mask: &[] }};"
        );
        return;
    };
    let plain = plain_str.as_bytes();
    let n = plain.len();
    assert!(n <= u16::MAX as usize, "secret slot too large");

    let mut seed = rng.next_u64();
    if seed == 0 {
        seed = 0x9E37_79B9_7F4A_7C15;
    }

    // Fisher-Yates 随机字节置换（打乱字符物理存储顺序）
    let mut perm: Vec<u16> = (0..n as u16).collect();
    for i in (1..n).rev() {
        let j = (rng.next_u64() as usize) % (i + 1);
        perm.swap(i, j);
    }

    let mut part_a = Vec::with_capacity(n);
    let mut part_b = Vec::with_capacity(n);
    let mut mask = Vec::with_capacity(n);
    for &orig_u16 in &perm {
        let orig = orig_u16 as usize;
        let m = rng.next_u8();
        let split = rng.next_u8();
        let ks = derive_byte(seed, orig, m);
        let enc = plain[orig].wrapping_add(ks) ^ m;
        part_a.push(enc ^ split);
        part_b.push(split);
        mask.push(m);
    }

    let _ = writeln!(
        out,
        "pub(crate) const SLOT_{idx:02}: SealedSlot = SealedSlot {{\n    seed: 0x{seed:016X}u64,\n    perm: &{perm:?},\n    part_a: &{part_a:?},\n    part_b: &{part_b:?},\n    mask: &{mask:?},\n}};"
    );
}

fn emit_sealed_secrets() {
    for env_name in ALL_ENV_VARS {
        println!("cargo:rerun-if-env-changed={env_name}");
    }

    let repo = repo_root();
    let tmdb = resolve_mirror_secret(
        &repo,
        "FNTV_TMDB_SECRET",
        &["secrets/tmdb-mirror/.secret.local", "secrets/tmdb.local"],
    );
    let bgm = resolve_mirror_secret(
        &repo,
        "FNTV_BGM_SECRET",
        &["secrets/bgm-mirror/.secret.local", "secrets/bgm.local"],
    );
    let gh = resolve_mirror_secret(
        &repo,
        "FNTV_GH_SECRET",
        &["secrets/gh-mirror/.secret.local", "secrets/gh.local"],
    );

    let mut missing_mirrors = Vec::new();
    if tmdb.is_none() {
        missing_mirrors.push("FNTV_TMDB_SECRET");
    }
    if bgm.is_none() {
        missing_mirrors.push("FNTV_BGM_SECRET");
    }
    if gh.is_none() {
        missing_mirrors.push("FNTV_GH_SECRET");
    }
    if !missing_mirrors.is_empty() {
        println!(
            "cargo:warning=未注入镜像准入密钥 {:?}：对应镜像功能将降级直连官方域（第三方 fork 预期行为）",
            missing_mirrors
        );
    }

    let (authx_k, authx_s) = load_authx(&repo);
    let opensub = load_opensub(&repo);
    let [c115_id, c115_sec, cbd_id, cbd_sec, c123_id, c123_sec] = load_cloud_apps(&repo);

    let out_dir = std::env::var("OUT_DIR").expect("OUT_DIR must be set by cargo");
    let mut rng = SplitMix64::from_entropy(0x517C_C1B7_2722_0A95, &out_dir);

    let authx_ok = usize::from(authx_k.is_some() && authx_s.is_some());
    let tmdb_ok = usize::from(tmdb.is_some());
    let bgm_ok = usize::from(bgm.is_some());
    let gh_ok = usize::from(gh.is_some());
    let osub_ok = usize::from(opensub.is_some());
    let cloud_cnt = [&c115_id, &c115_sec, &cbd_id, &cbd_sec, &c123_id, &c123_sec]
        .iter()
        .filter(|v| v.is_some())
        .count();

    let mut code = String::with_capacity(8192);
    code.push_str("// @generated by build.rs — 编译期密封密钥表（不含明文）\n");
    let _ = writeln!(
        code,
        "pub(crate) const VAULT_SEAL_TAG: &str = \"ANIBOX_VAULT_SEALED:v1|authx={authx_ok}|tmdb={tmdb_ok}|bgm={bgm_ok}|gh={gh_ok}|cloud={cloud_cnt}|osub={osub_ok}\";"
    );

    let slots: [Option<&str>; 12] = [
        tmdb.as_deref(),
        bgm.as_deref(),
        gh.as_deref(),
        authx_k.as_deref(),
        authx_s.as_deref(),
        opensub.as_deref(),
        c115_id.as_deref(),
        c115_sec.as_deref(),
        cbd_id.as_deref(),
        cbd_sec.as_deref(),
        c123_id.as_deref(),
        c123_sec.as_deref(),
    ];
    for (idx, val) in slots.iter().enumerate() {
        write_slot_code(&mut code, idx, *val, &mut rng);
    }

    let dest = Path::new(&out_dir).join("sealed_secrets.rs");
    std::fs::write(&dest, code).expect("write sealed_secrets.rs");
}
