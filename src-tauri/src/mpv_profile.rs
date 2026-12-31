//! mpv 硬件自适应渲染档位与低配自动降级模块。
//!
//! 背景：
//!   · 早期出厂 `mpv-user.conf` 按高端独显（RTX 5070）锁死了 `vo=gpu-next` +
//!     `scale=ewa_lanczossharp` + `cscale=ewa_lanczossharp` + `deband-iterations=3` +
//!     `icc-profile-auto=yes` + `hdr-compute-peak=yes`，叠加 `thumbz` 后台软解缩略图
//!     120 张、`fntv_format_badge` 挂 CPU `cropdetect` 滤镜、`modernz` 100 强度模糊底栏。
//!   · 在老核显（如 Intel HD Graphics 530 / UHD 620 / AMD Vega 3）或低配电脑上，
//!     哪怕用户关闭了 GLSL 着色器，这套隐性高配渲染链也会把 GPU 帧时间拉爆导致
//!     「一帧一帧跳着播 / 甚至 mpv 卡死」。
//!
//! 方案：
//!   · 4 种配置值：`auto`（默认，按本机显卡 + 内存 + CPU 自适应）/ `low`（流畅兼容）/
//!     `balanced`（均衡）/ `quality`（高画质）。
//!   · 通过 mpv 启动命令行参数（优先级高于 `mpv.conf` / `mpv-user.conf`）统一下发，
//!     确保升级老用户无需手动清理旧配置即可立即生效。
//!   · 同时配合 `scripts/fntv_perf_guard.lua` 做运行期掉帧自动兜底降级。

use serde::Serialize;
use std::sync::OnceLock;

/// 用户可选的渲染档位模式（写入 config.json）。
pub const PROFILE_AUTO: &str = "auto";
pub const PROFILE_LOW: &str = "low";
pub const PROFILE_BALANCED: &str = "balanced";
pub const PROFILE_QUALITY: &str = "quality";

/// 实际生效的三档硬件渲染等级。
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum MpvRenderTier {
    Low = 0,
    Balanced = 1,
    Quality = 2,
}

impl MpvRenderTier {
    pub fn as_str(self) -> &'static str {
        match self {
            MpvRenderTier::Low => PROFILE_LOW,
            MpvRenderTier::Balanced => PROFILE_BALANCED,
            MpvRenderTier::Quality => PROFILE_QUALITY,
        }
    }
}

/// 硬件能力快照（进程内缓存，零重复系统调用）。
#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct HardwareSnapshot {
    pub gpus: Vec<String>,
    pub primary_gpu: String,
    pub memory_mb: u64,
    pub cpu_cores: usize,
    pub recommended_tier: MpvRenderTier,
}

/// 校验配置串是否合法（白名单）。
pub fn is_valid_profile(s: &str) -> bool {
    matches!(
        s.trim(),
        PROFILE_AUTO | PROFILE_LOW | PROFILE_BALANCED | PROFILE_QUALITY
    )
}

/// 规范化配置串（非法/空回落 auto）。
pub fn normalize_profile(s: &str) -> &'static str {
    match s.trim() {
        PROFILE_LOW => PROFILE_LOW,
        PROFILE_BALANCED => PROFILE_BALANCED,
        PROFILE_QUALITY => PROFILE_QUALITY,
        _ => PROFILE_AUTO,
    }
}

/// 从显卡列表中挑出性能最高的一块作为主判档依据（兼容核显 + 独显笔记本）。
pub fn pick_primary_gpu<'a>(gpus: &'a [String]) -> Option<&'a str> {
    gpus.iter()
        .max_by_key(|name| gpu_score(name))
        .map(|s| s.as_str())
}

/// 仅按显卡名称估算渲染能力分值（分值越高越强，用于多卡择优与分档）。
fn gpu_score(name: &str) -> u8 {
    match classify_gpu_name(name) {
        MpvRenderTier::Quality => 3,
        MpvRenderTier::Balanced => 2,
        MpvRenderTier::Low => 1,
    }
}

/// 按显卡名做静态分档（纯函数，覆盖桌面/笔记本常见 NVIDIA / AMD / Intel / 虚拟适配器）。
pub fn classify_gpu_name(name: &str) -> MpvRenderTier {
    let raw = name.trim();
    if raw.is_empty() {
        return MpvRenderTier::Low;
    }
    let low = raw.to_ascii_lowercase();

    // 1) 虚拟机 / 软渲染 / 远程基础显示适配器 → 强制 Low
    if low.contains("microsoft basic")
        || low.contains("vmware")
        || low.contains("virtualbox")
        || low.contains("parallels")
        || low.contains("llvmpipe")
        || low.contains("swiftshader")
        || low.contains("qxl")
        || low.contains("remote")
        || low.contains("virtual")
    {
        return MpvRenderTier::Low;
    }

    // 2) NVIDIA
    if low.contains("nvidia") || low.contains("geforce") || low.contains("quadro") || low.contains("rtx") {
        // RTX 全系（20/30/40/50 及工作站 RTX A/Ada）→ Quality
        if low.contains("rtx") {
            return MpvRenderTier::Quality;
        }
        // GTX 系列细分
        if let Some(num) = extract_model_number(&low, "gtx") {
            return match num {
                1070..=1090 | 1660..=1690 | 980..=990 => MpvRenderTier::Quality,
                950..=979 | 1050..=1069 | 1650..=1659 => MpvRenderTier::Balanced,
                _ => MpvRenderTier::Low, // GTX 4xx/5xx/6xx/7xx 等老卡
            };
        }
        if low.contains("titan") {
            return MpvRenderTier::Quality;
        }
        // MX 轻薄本独显
        if let Some(num) = extract_model_number(&low, "mx") {
            return if num >= 350 {
                MpvRenderTier::Balanced
            } else {
                MpvRenderTier::Low
            };
        }
        // GT / 老 GeForce 亮机卡 → Low
        if low.contains("gt ") || low.contains("gt7") || low.contains("gt10") || low.contains("geforce ") {
            return MpvRenderTier::Low;
        }
        return MpvRenderTier::Balanced;
    }

    // 3) AMD Radeon
    if low.contains("amd") || low.contains("radeon") || low.contains("ati ") {
        // RX 独显细分
        if let Some(num) = extract_model_number(&low, "rx") {
            return match num {
                6600..=6999 | 7600..=7999 | 9000..=9999 | 5600..=5799 => MpvRenderTier::Quality,
                470..=599 | 5500..=5599 | 6400..=6599 | 7500..=7599 => MpvRenderTier::Balanced,
                _ => MpvRenderTier::Low, // RX 540 / 550 / 460 等入门老卡
            };
        }
        if low.contains("radeon vii") || low.contains("vega 56") || low.contains("vega 64") {
            return MpvRenderTier::Quality;
        }
        // 现代高性能核显（680M / 760M / 780M / 880M / 890M）
        if low.contains("680m")
            || low.contains("760m")
            || low.contains("780m")
            || low.contains("880m")
            || low.contains("890m")
            || low.contains("660m")
            || low.contains("740m")
        {
            return MpvRenderTier::Balanced;
        }
        // Vega 核显：Vega 3 算力很弱归 Low，Vega 6/7/8/10/11 归 Balanced
        if low.contains("vega 3") || low.contains("vega 2") {
            return MpvRenderTier::Low;
        }
        if low.contains("vega") {
            return MpvRenderTier::Balanced;
        }
        // 古董 Radeon HD / R2-R7 核显与亮机卡 → Low
        if low.contains("radeon hd")
            || low.contains("r2 ")
            || low.contains("r3 ")
            || low.contains("r4 ")
            || low.contains("r5 ")
            || low.contains("r6 ")
            || low.contains("r7 ")
            || low.contains("(tm) r2")
            || low.contains("(tm) r3")
            || low.contains("(tm) r4")
            || low.contains("(tm) r5")
            || low.contains("(tm) r6")
            || low.contains("(tm) r7")
        {
            return MpvRenderTier::Low;
        }
        // 通用 "AMD Radeon(TM) Graphics"（锐龙 4000~8000 系核显）→ Balanced
        if low.contains("radeon(tm) graphics") || low.contains("radeon graphics") {
            return MpvRenderTier::Balanced;
        }
        return MpvRenderTier::Low;
    }

    // 4) Intel（核显 + Arc 独显）
    if low.contains("intel") {
        // Intel Arc 独显（A580 / A750 / A770 / B570 / B580 等）
        if low.contains("arc") {
            if let Some(num) = extract_arc_discrete_number(&low) {
                return if num >= 500 {
                    MpvRenderTier::Quality
                } else {
                    MpvRenderTier::Balanced
                };
            }
            // Arc 核显（Meteor Lake / Lunar Lake "Intel(R) Arc(TM) Graphics" / 130V / 140V）
            return MpvRenderTier::Balanced;
        }
        // Intel Iris Xe（11~13 代核显）→ Balanced；老 Iris 5xx/6xx/Plus → Low
        if low.contains("iris") && low.contains("xe") {
            return MpvRenderTier::Balanced;
        }
        // Intel UHD：730/750/770（11~14 代桌面核显）归 Balanced；600/605/610/615/620/630 及老无编号 UHD 归 Low
        if low.contains("uhd") {
            if let Some(num) = extract_model_number(&low, "uhd") {
                return if num >= 730 {
                    MpvRenderTier::Balanced
                } else {
                    MpvRenderTier::Low
                };
            }
            return MpvRenderTier::Low;
        }
        // Intel HD Graphics（如 HD 530 / 4600 / 520 / 620 / 630）与 GMA → 全部归 Low
        return MpvRenderTier::Low;
    }

    // 5) Apple Silicon（macOS 兼容）
    if low.contains("apple m") {
        return MpvRenderTier::Balanced;
    }

    // 其它未识别显卡保守取 Balanced，绝不默认 Quality
    MpvRenderTier::Balanced
}

/// 在关键字后提取首个 2~4 位型号数字（如 `"gtx 1660 ti"` → `Some(1660)`，`"uhd graphics 770"` → `Some(770)`）。
fn extract_model_number(low: &str, keyword: &str) -> Option<u32> {
    let idx = low.find(keyword)?;
    let rest = &low[idx + keyword.len()..];
    let bytes = rest.as_bytes();
    let mut i = 0;
    while i < bytes.len() && !bytes[i].is_ascii_digit() {
        i += 1;
    }
    let start = i;
    while i < bytes.len() && bytes[i].is_ascii_digit() {
        i += 1;
    }
    if i > start {
        rest[start..i].parse::<u32>().ok()
    } else {
        None
    }
}

/// 识别 Intel Arc 独显型号（A380 / A580 / A750 / A770 / B570 / B580），排除核显 130V/140V。
fn extract_arc_discrete_number(low: &str) -> Option<u32> {
    let idx = low.find("arc")?;
    let rest = &low[idx + 3..];
    for tok in rest.split(|c: char| !c.is_ascii_alphanumeric()) {
        if tok.len() >= 4 {
            let b = tok.as_bytes();
            if (b[0] == b'a' || b[0] == b'b') && b[1..].iter().all(|c| c.is_ascii_digit()) {
                return tok[1..].parse::<u32>().ok();
            }
        }
    }
    None
}

/// 按硬件画像推算自动推荐档位（不考虑用户手动覆写与 perf_mode）。
pub fn recommend_tier(gpus: &[String], memory_mb: u64, cpu_cores: usize) -> MpvRenderTier {
    let mut tier = pick_primary_gpu(gpus)
        .map(classify_gpu_name)
        .unwrap_or(MpvRenderTier::Low);

    // 内存过小（≤ 6GB）的老机器：无论显卡是什么，强制降到 Low 保护内存与流畅度
    if memory_mb > 0 && memory_mb <= 6144 {
        return MpvRenderTier::Low;
    }
    // 8GB 内存且非高端独显 → 不升 Quality
    if memory_mb > 0 && memory_mb <= 8192 && tier == MpvRenderTier::Quality {
        tier = MpvRenderTier::Balanced;
    }
    // CPU 逻辑核心 ≤ 4（如老双核四线程 / 老四核无超线程）且非高端独显 → 降到 Low
    if cpu_cores > 0 && cpu_cores <= 4 && tier != MpvRenderTier::Quality {
        tier = MpvRenderTier::Low;
    }
    tier
}

/// 获取本机硬件画像（进程内缓存一次）。
pub fn detect_hardware() -> HardwareSnapshot {
    static SNAP: OnceLock<HardwareSnapshot> = OnceLock::new();
    SNAP.get_or_init(|| {
        let gpus = crate::gpu_info::gpu_names();
        let primary_gpu = pick_primary_gpu(&gpus).unwrap_or("").to_string();
        let memory_mb = crate::gpu_info::total_memory_mb();
        let cpu_cores = crate::gpu_info::cpu_logical_cores();
        let recommended_tier = recommend_tier(&gpus, memory_mb, cpu_cores);
        HardwareSnapshot {
            gpus,
            primary_gpu,
            memory_mb,
            cpu_cores,
            recommended_tier,
        }
    })
    .clone()
}

/// 计算最终生效档位：
///   · 用户显式选 `low` / `balanced` / `quality` 时严格尊重用户选择；
///   · 选 `auto`（默认）时：若开启「性能模式（perf_mode）」强制 `Low`，否则采用硬件推荐档。
pub fn resolve_tier(requested: &str, hw: &HardwareSnapshot, perf_mode: bool) -> MpvRenderTier {
    match normalize_profile(requested) {
        PROFILE_LOW => MpvRenderTier::Low,
        PROFILE_BALANCED => MpvRenderTier::Balanced,
        PROFILE_QUALITY => MpvRenderTier::Quality,
        _ => {
            if perf_mode {
                MpvRenderTier::Low
            } else {
                hw.recommended_tier
            }
        }
    }
}

/// 生成 mpv 启动命令行覆盖参数。
///
/// 命令行参数优先级（flags=8）高于 `mpv.conf` / `mpv-user.conf`（flags=4）及
/// `script-opts/*.conf`，保证任何老安装目录残留都能被准确覆盖，无需手动改文件。
pub fn build_mpv_profile_args(tier: MpvRenderTier, glass_blur_enabled: bool) -> Vec<String> {
    let mut args: Vec<String> = Vec::new();

    // 所有档位共用的「去毒化」开关：
    //   1) 禁止 modernz 对本地代理 URL 调 yt-dlp 估算大小（白起失败子进程）
    //   2) 禁止 thumbz 后台自动预渲染 120 张 storyboard（抢老 CPU + 触发 115 并发风控 403）
    //   3) 禁止 fntv_format_badge 起播插 CPU cropdetect 滤镜（打断零拷贝硬解）
    args.push("--script-opts-append=modernz-download_button=no".into());
    args.push("--script-opts-append=thumbz-storyboard=0".into());
    args.push("--script-opts-append=fntv_format_badge-crop_detect=no".into());
    args.push(format!(
        "--script-opts-append=fntv_perf_guard-tier={}",
        tier.as_str()
    ));
    args.push(format!(
        "--script-opts-append=fntv_shader-tier={}",
        tier.as_str()
    ));

    match tier {
        MpvRenderTier::Low => {
            // 流畅兼容档：面向老核显（HD 530 / UHD 620 / Vega 3）与低配机
            args.push("--vo=gpu".into());
            args.push("--hwdec=auto-safe".into());
            args.push("--scale=bilinear".into());
            args.push("--dscale=bilinear".into());
            args.push("--cscale=bilinear".into());
            args.push("--deband=no".into());
            args.push("--icc-profile-auto=no".into());
            args.push("--hdr-compute-peak=no".into());
            // 适度收紧解复用缓冲，避免低内存机器吃满 RAM
            args.push("--demuxer-max-bytes=64MiB".into());
            args.push("--demuxer-max-back-bytes=16MiB".into());
            args.push("--demuxer-readahead-secs=60".into());
            // 脚本与 UI 特效全面降载
            args.push("--script-opts-append=fntv_aq-tier=low".into());
            args.push("--script-opts-append=fntv_aq-smart_deband=no".into());
            args.push("--script-opts-append=fntv_aq-auto_chroma=no".into());
            args.push("--script-opts-append=thumbz-network=no".into());
            args.push("--script-opts-append=thumbz-precise=no".into());
            args.push("--script-opts-append=thumbfast-network=no".into());
            args.push("--script-opts-append=modernz-glass_blur=no".into());
            args.push("--script-opts-append=modernz-glass_refraction=no".into());
            args.push("--script-opts-append=modernz-fade_blur_strength=0".into());
            args.push("--script-opts-append=modernz-window_fade_blur_strength=0".into());
            args.push("--script-opts-append=modernz-reduce_motion=yes".into());
            args.push("--script-opts-append=menu_style-glass_enabled=no".into());
            args.push("--script-opts-append=menu_style-glass_blur=no".into());
            args.push("--script-opts-append=menu_style-glass_refraction=no".into());
        }
        MpvRenderTier::Balanced => {
            // 均衡档：面向现代核显（Iris Xe / 780M / Vega 8）与入门/中端独显
            args.push("--vo=gpu-next".into());
            args.push("--hwdec=auto".into());
            args.push("--scale=spline36".into());
            args.push("--dscale=hermite".into());
            args.push("--cscale=bilinear".into());
            args.push("--deband=no".into());
            args.push("--icc-profile-auto=no".into());
            args.push("--hdr-compute-peak=no".into());
            args.push("--script-opts-append=fntv_aq-tier=medium".into());
            args.push("--script-opts-append=thumbz-precise=no".into());
            args.push("--script-opts-append=modernz-fade_blur_strength=0".into());
            args.push("--script-opts-append=modernz-window_fade_blur_strength=0".into());
            if !glass_blur_enabled {
                args.push("--script-opts-append=modernz-glass_blur=no".into());
                args.push("--script-opts-append=modernz-glass_refraction=no".into());
                args.push("--script-opts-append=menu_style-glass_blur=no".into());
                args.push("--script-opts-append=menu_style-glass_refraction=no".into());
            }
        }
        MpvRenderTier::Quality => {
            // 高画质档：面向中高端独显（RTX / RX 6600+ / Arc A5xx+）
            args.push("--vo=gpu-next".into());
            args.push("--hwdec=auto".into());
            args.push("--scale=ewa_lanczossharp".into());
            args.push("--dscale=hermite".into());
            args.push("--cscale=ewa_lanczossharp".into());
            args.push("--deband=yes".into());
            args.push("--deband-iterations=3".into());
            args.push("--deband-threshold=48".into());
            args.push("--deband-range=18".into());
            args.push("--deband-grain=6".into());
            args.push("--icc-profile-auto=yes".into());
            args.push("--hdr-compute-peak=yes".into());
            args.push("--script-opts-append=fntv_aq-tier=high".into());
            args.push("--script-opts-append=thumbz-precise=no".into());
            args.push("--script-opts-append=modernz-fade_blur_strength=0".into());
            args.push("--script-opts-append=modernz-window_fade_blur_strength=0".into());
            if !glass_blur_enabled {
                args.push("--script-opts-append=modernz-glass_blur=no".into());
                args.push("--script-opts-append=modernz-glass_refraction=no".into());
                args.push("--script-opts-append=menu_style-glass_blur=no".into());
                args.push("--script-opts-append=menu_style-glass_refraction=no".into());
            }
        }
    }

    args
}

/// 随包 mpv（clear 透明悬浮皮肤）核心交互与皮肤门控命令行兜底参数。
///
/// 原因：命令行 `--script-opts-append` 优先级（flags=8）高于 `script-opts/*.conf`（flags=4）：
///   1) 下发 `anibox_skin=clear`：即使安装目录只读或 `anibox_skin.conf` 写入失败，`modernz` /
///      `uosc` / `uosc_danmaku` / `anibox_subtitle` 仍能一致识别 `clear` 皮肤，杜绝双 UI 全灭；
///   2) 强制锁定 `deadzonesize=0.0`、`windowcontrols_independent=no` 与顶/底栏可见项：
///      彻底免疫老版本或商店版 `<AppData>/mpv-portable-config/script-opts/modernz.conf`
///      残留 `deadzonesize=1.0` / `windowcontrols_independent=yes` 导致的「鼠标在画面晃动呼不出
///      导航条、弹幕、返回和关闭 ✗」。
pub fn build_modernz_guard_args() -> Vec<String> {
    vec![
        "--script-opts-append=anibox_skin=clear".into(),
        "--script-opts-append=modernz-deadzonesize=0.0".into(),
        "--script-opts-append=modernz-windowcontrols_independent=no".into(),
        "--script-opts-append=modernz-window_top_bar=auto".into(),
        "--script-opts-append=modernz-window_controls=yes".into(),
        "--script-opts-append=modernz-showwindowed=yes".into(),
        "--script-opts-append=modernz-showfullscreen=yes".into(),
        "--script-opts-append=modernz-visibility=auto".into(),
    ]
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn classify_low_end_igpus_and_virtual_adapters() {
        assert_eq!(classify_gpu_name("Intel(R) HD Graphics 530"), MpvRenderTier::Low);
        assert_eq!(classify_gpu_name("Intel(R) UHD Graphics 620"), MpvRenderTier::Low);
        assert_eq!(classify_gpu_name("Intel(R) UHD Graphics 630"), MpvRenderTier::Low);
        assert_eq!(classify_gpu_name("Intel(R) HD Graphics 4600"), MpvRenderTier::Low);
        assert_eq!(classify_gpu_name("AMD Radeon(TM) Vega 3 Graphics"), MpvRenderTier::Low);
        assert_eq!(classify_gpu_name("AMD Radeon R5 Graphics"), MpvRenderTier::Low);
        assert_eq!(classify_gpu_name("NVIDIA GeForce GT 1030"), MpvRenderTier::Low);
        assert_eq!(classify_gpu_name("NVIDIA GeForce MX150"), MpvRenderTier::Low);
        assert_eq!(classify_gpu_name("Microsoft Basic Display Adapter"), MpvRenderTier::Low);
        assert_eq!(classify_gpu_name(""), MpvRenderTier::Low);
    }

    #[test]
    fn classify_balanced_modern_igpus_and_midrange() {
        assert_eq!(classify_gpu_name("Intel(R) Iris(R) Xe Graphics"), MpvRenderTier::Balanced);
        assert_eq!(classify_gpu_name("Intel(R) UHD Graphics 770"), MpvRenderTier::Balanced);
        assert_eq!(classify_gpu_name("Intel(R) Arc(TM) Graphics"), MpvRenderTier::Balanced);
        assert_eq!(classify_gpu_name("AMD Radeon 780M Graphics"), MpvRenderTier::Balanced);
        assert_eq!(classify_gpu_name("AMD Radeon(TM) Graphics"), MpvRenderTier::Balanced);
        assert_eq!(classify_gpu_name("NVIDIA GeForce GTX 1060 6GB"), MpvRenderTier::Balanced);
        assert_eq!(classify_gpu_name("NVIDIA GeForce GTX 1650"), MpvRenderTier::Balanced);
    }

    #[test]
    fn classify_quality_discrete_gpus() {
        assert_eq!(classify_gpu_name("NVIDIA GeForce RTX 5070"), MpvRenderTier::Quality);
        assert_eq!(classify_gpu_name("NVIDIA GeForce RTX 3060 Laptop GPU"), MpvRenderTier::Quality);
        assert_eq!(classify_gpu_name("NVIDIA GeForce GTX 1660 Ti"), MpvRenderTier::Quality);
        assert_eq!(classify_gpu_name("AMD Radeon RX 7800 XT"), MpvRenderTier::Quality);
        assert_eq!(classify_gpu_name("AMD Radeon RX 6700 XT"), MpvRenderTier::Quality);
        assert_eq!(classify_gpu_name("Intel(R) Arc(TM) A770 Graphics"), MpvRenderTier::Quality);
        assert_eq!(classify_gpu_name("Intel(R) Arc(TM) B580 Graphics"), MpvRenderTier::Quality);
    }

    #[test]
    fn dual_gpu_laptop_prefers_discrete_gpu() {
        let gpus = vec![
            "Intel(R) HD Graphics 530".to_string(),
            "NVIDIA GeForce RTX 4060 Laptop GPU".to_string(),
        ];
        assert_eq!(
            pick_primary_gpu(&gpus),
            Some("NVIDIA GeForce RTX 4060 Laptop GPU")
        );
        assert_eq!(recommend_tier(&gpus, 16384, 16), MpvRenderTier::Quality);
    }

    #[test]
    fn low_ram_or_low_cpu_forces_downgrade() {
        let mid = vec!["Intel(R) Iris(R) Xe Graphics".to_string()];
        assert_eq!(recommend_tier(&mid, 4096, 8), MpvRenderTier::Low);
        assert_eq!(recommend_tier(&mid, 16384, 4), MpvRenderTier::Low);
        assert_eq!(recommend_tier(&mid, 16384, 8), MpvRenderTier::Balanced);

        let high = vec!["NVIDIA GeForce RTX 3060".to_string()];
        assert_eq!(recommend_tier(&high, 8192, 12), MpvRenderTier::Balanced);
        assert_eq!(recommend_tier(&high, 16384, 12), MpvRenderTier::Quality);
    }

    #[test]
    fn resolve_tier_respects_manual_override_and_perf_mode() {
        let hw = HardwareSnapshot {
            gpus: vec!["Intel(R) HD Graphics 530".into()],
            primary_gpu: "Intel(R) HD Graphics 530".into(),
            memory_mb: 16384,
            cpu_cores: 8,
            recommended_tier: MpvRenderTier::Low,
        };
        assert_eq!(resolve_tier("auto", &hw, false), MpvRenderTier::Low);
        assert_eq!(resolve_tier("quality", &hw, false), MpvRenderTier::Quality);

        let hw_high = HardwareSnapshot {
            gpus: vec!["NVIDIA GeForce RTX 5070".into()],
            primary_gpu: "NVIDIA GeForce RTX 5070".into(),
            memory_mb: 32768,
            cpu_cores: 16,
            recommended_tier: MpvRenderTier::Quality,
        };
        assert_eq!(resolve_tier("auto", &hw_high, false), MpvRenderTier::Quality);
        assert_eq!(resolve_tier("auto", &hw_high, true), MpvRenderTier::Low);
        assert_eq!(resolve_tier("balanced", &hw_high, true), MpvRenderTier::Balanced);
    }

    #[test]
    fn low_tier_args_disable_all_heavy_options() {
        let args = build_mpv_profile_args(MpvRenderTier::Low, true);
        assert!(args.contains(&"--vo=gpu".to_string()));
        assert!(args.contains(&"--scale=bilinear".to_string()));
        assert!(args.contains(&"--cscale=bilinear".to_string()));
        assert!(args.contains(&"--deband=no".to_string()));
        assert!(args.contains(&"--icc-profile-auto=no".to_string()));
        assert!(args.contains(&"--hdr-compute-peak=no".to_string()));
        assert!(args.contains(&"--script-opts-append=thumbz-network=no".to_string()));
        assert!(args.contains(&"--script-opts-append=thumbz-storyboard=0".to_string()));
        assert!(args.contains(&"--script-opts-append=modernz-glass_blur=no".to_string()));
        assert!(args.contains(&"--script-opts-append=fntv_format_badge-crop_detect=no".to_string()));
    }

    #[test]
    fn modernz_guard_args_override_legacy_deadzone_and_skin_gate() {
        let args = build_modernz_guard_args();
        assert!(args.contains(&"--script-opts-append=anibox_skin=clear".to_string()));
        assert!(args.contains(&"--script-opts-append=modernz-deadzonesize=0.0".to_string()));
        assert!(args.contains(&"--script-opts-append=modernz-windowcontrols_independent=no".to_string()));
        assert!(args.contains(&"--script-opts-append=modernz-window_controls=yes".to_string()));
        assert!(args.contains(&"--script-opts-append=modernz-visibility=auto".to_string()));
    }
}
