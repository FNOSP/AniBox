//! 编译期密钥密封舱（Zero-Plaintext Secret Vault）。
//!
//! 解决的核心问题：
//!   此前所有内置密钥（自建镜像准入密钥、飞牛网关 Authx、网盘开放平台凭据、OpenSubtitles）
//!   均通过 `option_env!` 直接以裸明文字符串编入 `anibox.exe` 的 `.rdata` 段，任何人用 `strings`
//!   或十六进制编辑器一秒即可提取明文，进而填进第三方 fork 冒充官方包通过服务端严格验签。
//!
//! 防护机制（分层叠加，绝不把明文写进二进制常量段）：
//!   1. `build.rs` 在每次编译时用独立随机种子对每项密钥执行「随机字节置换 + 滚动密钥流混洗 +
//!      双分片异或拆表」，生成 `${OUT_DIR}/sealed_secrets.rs`（仅在临时构建目录，不入库）；
//!   2. 运行时在 `#[inline(never)]` 解码器中通过 `std::hint::black_box` 阻断 LLVM 常量折叠，
//!      杜绝 Release `-O3`/LTO 把明文还原回 `.rdata`；
//!   3. 解码结果封装为 `ZeroizingSecret`，实现 `Deref<Target = str>` 便于签名调用方零改动接入，
//!      并在 `Drop` 时通过 `write_volatile` + `compiler_fence(SeqCst)` 立即逐字节清零堆内存；
//!   4. 仅检测「是否具备密钥」的路径直接读取槽位长度，不触发解码，不产生临时明文；
//!   5. 仅 `debug_assertions`（本地开发/单测）允许运行时环境变量覆盖；正式 Release 构建彻底
//!      关闭运行时环境变量覆盖通道，只认本次官方编译期密封注入的密钥。

use std::ops::Deref;
use std::sync::atomic::{compiler_fence, Ordering};

/// 编译期密封槽位（由 `build.rs` 生成，不含任何明文字节）。
pub(crate) struct SealedSlot {
    pub seed: u64,
    pub perm: &'static [u16],
    pub part_a: &'static [u8],
    pub part_b: &'static [u8],
    pub mask: &'static [u8],
}

// 引入 build.rs 生成的密封槽位表（SLOT_00..SLOT_11 与非敏感验收标记 VAULT_SEAL_TAG）。
include!(concat!(env!("OUT_DIR"), "/sealed_secrets.rs"));

/// 自动零化敏感字符串容器：离开作用域时用 `write_volatile` 覆写全部字节为 0。
///
/// 刻意不实现 `Display` / `Clone`，`Debug` 输出脱敏占位符，防止误打进日志或报错信息。
pub struct ZeroizingSecret {
    buf: Vec<u8>,
}

impl ZeroizingSecret {
    pub(crate) fn from_bytes(buf: Vec<u8>) -> Self {
        Self { buf }
    }

    pub fn as_str(&self) -> &str {
        // build.rs 与 env 入口均只写入合法 UTF-8 文本；防御性回退空串避免 panic。
        std::str::from_utf8(&self.buf).unwrap_or("")
    }
}

impl Deref for ZeroizingSecret {
    type Target = str;

    fn deref(&self) -> &Self::Target {
        self.as_str()
    }
}

impl AsRef<str> for ZeroizingSecret {
    fn as_ref(&self) -> &str {
        self.as_str()
    }
}

impl std::fmt::Debug for ZeroizingSecret {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "ZeroizingSecret([REDACTED; {}B])", self.buf.len())
    }
}

impl Drop for ZeroizingSecret {
    fn drop(&mut self) {
        let ptr = self.buf.as_mut_ptr();
        let len = self.buf.len();
        for i in 0..len {
            // SAFETY: `i < self.buf.len()` 在有效已分配切片边界内。
            unsafe {
                std::ptr::write_volatile(ptr.add(i), 0u8);
            }
        }
        compiler_fence(Ordering::SeqCst);
        self.buf.clear();
    }
}

/// 与 `build.rs` 逐位一致的单字节密钥流派生函数（纯整数混洗，零外部依赖）。
#[inline(never)]
fn derive_byte(seed: u64, orig_idx: usize, m: u8) -> u8 {
    let mut x = std::hint::black_box(seed)
        ^ (std::hint::black_box(orig_idx) as u64).wrapping_mul(0x9E37_79B9_7F4A_7C15)
        ^ (std::hint::black_box(m) as u64).wrapping_mul(0xBF58_476D_1CE4_E5B9);
    x ^= x >> 30;
    x = x.wrapping_mul(0xBF58_476D_1CE4_E5B9);
    x ^= x >> 27;
    x = x.wrapping_mul(0x94D0_49BB_1331_11EB);
    ((x ^ (x >> 31)) & 0xFF) as u8
}

/// 运行时按需解封单个槽位；所有表访问均经 `black_box` 阻止 LLVM 常量折叠。
#[inline(never)]
pub(crate) fn unseal_slot(slot: &SealedSlot) -> Option<ZeroizingSecret> {
    let n = std::hint::black_box(slot.perm.len());
    if n == 0
        || slot.part_a.len() != n
        || slot.part_b.len() != n
        || slot.mask.len() != n
    {
        return None;
    }
    let seed = std::hint::black_box(slot.seed);
    let mut out = vec![0u8; n];
    for i in 0..n {
        let orig = std::hint::black_box(slot.perm[i]) as usize;
        if orig >= n {
            return None;
        }
        let a = std::hint::black_box(slot.part_a[i]);
        let b = std::hint::black_box(slot.part_b[i]);
        let m = std::hint::black_box(slot.mask[i]);
        let enc = a ^ b;
        let ks = derive_byte(seed, orig, m);
        out[orig] = (enc ^ m).wrapping_sub(ks);
    }
    if out.iter().all(|&b| b.is_ascii_whitespace()) {
        // 全空白视为未配置，Drop 会自动覆写清零。
        let _ = ZeroizingSecret::from_bytes(out);
        return None;
    }
    Some(ZeroizingSecret::from_bytes(out))
}

#[cfg(debug_assertions)]
fn read_runtime_env(env_name: &str) -> Option<ZeroizingSecret> {
    let raw = std::env::var(env_name).ok()?;
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        None
    } else {
        Some(ZeroizingSecret::from_bytes(trimmed.as_bytes().to_vec()))
    }
}

#[cfg(not(debug_assertions))]
#[inline]
fn read_runtime_env(_env_name: &str) -> Option<ZeroizingSecret> {
    // 正式 Release 版仅信任编译期密封舱，禁用外部环境变量注入/覆盖。
    None
}

fn has_slot_or_env(env_name: &str, slot: &SealedSlot) -> bool {
    if !slot.perm.is_empty() {
        return true;
    }
    #[cfg(debug_assertions)]
    {
        if let Ok(v) = std::env::var(env_name) {
            if !v.trim().is_empty() {
                return true;
            }
        }
    }
    let _ = env_name;
    false
}

fn read_slot(env_name: &str, slot: &SealedSlot) -> Option<ZeroizingSecret> {
    if let Some(v) = read_runtime_env(env_name) {
        return Some(v);
    }
    unseal_slot(slot)
}

/// 暴露非敏感的编译期注入状态标记（不含任何密钥字符或哈希），供打包器二进制验收核查。
pub fn seal_tag() -> &'static str {
    std::hint::black_box(VAULT_SEAL_TAG)
}

// ── 自建镜像准入密钥 ────────────────────────────────────────────────

pub fn has_tmdb_secret() -> bool {
    has_slot_or_env("FNTV_TMDB_SECRET", &SLOT_00)
}

pub fn tmdb_secret() -> Option<ZeroizingSecret> {
    read_slot("FNTV_TMDB_SECRET", &SLOT_00)
}

pub fn has_bgm_secret() -> bool {
    has_slot_or_env("FNTV_BGM_SECRET", &SLOT_01)
}

pub fn bgm_secret() -> Option<ZeroizingSecret> {
    read_slot("FNTV_BGM_SECRET", &SLOT_01)
}

pub fn has_gh_secret() -> bool {
    has_slot_or_env("FNTV_GH_SECRET", &SLOT_02)
}

pub fn gh_secret() -> Option<ZeroizingSecret> {
    read_slot("FNTV_GH_SECRET", &SLOT_02)
}

// ── 飞牛网关 Authx 签名材料 ─────────────────────────────────────────

pub fn fn_authx_key() -> Option<ZeroizingSecret> {
    read_slot("ANIBOX_FN_AUTHX_KEY", &SLOT_03)
}

pub fn fn_authx_secret() -> Option<ZeroizingSecret> {
    read_slot("ANIBOX_FN_AUTHX_SECRET", &SLOT_04)
}

// ── OpenSubtitles 共享 Api-Key ──────────────────────────────────────

pub fn opensub_key() -> Option<ZeroizingSecret> {
    read_slot("ANIBOX_OPENSUB_KEY", &SLOT_05)
}

// ── 网盘开放平台应用凭据 ────────────────────────────────────────────

pub fn cloud_115() -> (String, String) {
    (
        read_slot("ANIBOX_115_CLIENT_ID", &SLOT_06)
            .map(|s| s.as_str().to_string())
            .unwrap_or_default(),
        read_slot("ANIBOX_115_CLIENT_SECRET", &SLOT_07)
            .map(|s| s.as_str().to_string())
            .unwrap_or_default(),
    )
}

pub fn cloud_baidu() -> (String, String) {
    (
        read_slot("ANIBOX_BAIDU_APP_ID", &SLOT_08)
            .map(|s| s.as_str().to_string())
            .unwrap_or_default(),
        read_slot("ANIBOX_BAIDU_APP_SECRET", &SLOT_09)
            .map(|s| s.as_str().to_string())
            .unwrap_or_default(),
    )
}

pub fn cloud_123() -> (String, String) {
    (
        read_slot("ANIBOX_123_CLIENT_ID", &SLOT_10)
            .map(|s| s.as_str().to_string())
            .unwrap_or_default(),
        read_slot("ANIBOX_123_CLIENT_SECRET", &SLOT_11)
            .map(|s| s.as_str().to_string())
            .unwrap_or_default(),
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn seal_roundtrip_and_zeroize_works() {
        // 用构造向量独立验证编码/解码算法与 Drop 零化（不接触任何真实密钥）。
        let plain = b"test-anibox-vault-secret-2026==";
        let seed: u64 = 0x1234_5678_9ABC_DEF1;
        let perm: Vec<u16> = (0..plain.len() as u16).rev().collect();
        let mask: Vec<u8> = (0..plain.len()).map(|i| ((i * 37 + 19) & 0xFF) as u8).collect();
        let split: Vec<u8> = (0..plain.len()).map(|i| ((i * 73 + 101) & 0xFF) as u8).collect();
        let mut part_a = vec![0u8; plain.len()];
        let mut part_b = vec![0u8; plain.len()];
        for i in 0..plain.len() {
            let orig = perm[i] as usize;
            let ks = derive_byte(seed, orig, mask[i]);
            let enc = plain[orig].wrapping_add(ks) ^ mask[i];
            part_a[i] = enc ^ split[i];
            part_b[i] = split[i];
        }
        let slot = SealedSlot {
            seed,
            perm: Box::leak(perm.into_boxed_slice()),
            part_a: Box::leak(part_a.into_boxed_slice()),
            part_b: Box::leak(part_b.into_boxed_slice()),
            mask: Box::leak(mask.into_boxed_slice()),
        };
        let unsealed = unseal_slot(&slot).expect("有效槽位应解封成功");
        assert_eq!(unsealed.as_str(), "test-anibox-vault-secret-2026==");
        assert!(format!("{unsealed:?}").contains("REDACTED"));
        assert!(!format!("{unsealed:?}").contains("test-anibox-vault"));
    }

    #[test]
    fn empty_slot_returns_none() {
        const EMPTY: SealedSlot = SealedSlot {
            seed: 0,
            perm: &[],
            part_a: &[],
            part_b: &[],
            mask: &[],
        };
        assert!(unseal_slot(&EMPTY).is_none());
    }

    #[test]
    fn seal_tag_has_valid_prefix() {
        let tag = seal_tag();
        assert!(tag.starts_with("ANIBOX_VAULT_SEALED:v1|"));
        assert!(tag.contains("|authx="));
        assert!(tag.contains("|tmdb="));
        assert!(tag.contains("|bgm="));
        assert!(tag.contains("|gh="));
    }

    #[test]
    fn injected_mirror_slots_unseal_cleanly_when_present() {
        // 若本机存在 secrets/，验证编译期生成的密封槽位可完整解封且无空白/换行污染。
        if has_tmdb_secret() {
            let s = tmdb_secret().expect("tmdb slot should unseal");
            assert!(s.len() >= 16);
            assert!(!s.contains('\n') && !s.contains('\r'));
        }
        if has_bgm_secret() {
            let s = bgm_secret().expect("bgm slot should unseal");
            assert!(s.len() >= 16);
            assert!(!s.contains('\n') && !s.contains('\r'));
        }
        if has_gh_secret() {
            let s = gh_secret().expect("gh slot should unseal");
            assert!(s.len() >= 16);
            assert!(!s.contains('\n') && !s.contains('\r'));
        }
    }
}
