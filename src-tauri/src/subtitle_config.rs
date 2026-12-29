//! 桌面端 MPV 字幕调节持久化配置（`anibox-subtitle.json`）模型与纯校验模块。
//!
//! 与 `tools/mpv-scripts/anibox_subtitle.lua` 共用同一份配置文件：
//!   `%APPDATA%\com.anibox.app\anibox-subtitle.json`（Linux/macOS 为对应 `app_data_dir`）。
//! 桌面端「设置 > 字幕」保存后写入本文件，若 mpv 正在播放则通过 IPC 发送
//! `["script-message-to", "anibox_subtitle", "reload-config"]` 实现秒级热更新。

use serde::{Deserialize, Serialize};

pub const SUBTITLE_CONFIG_FILE: &str = "anibox-subtitle.json";
pub const SUBTITLE_SCHEMA_VERSION: u32 = 2;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct SubtitleStyleConfig {
    /// 配置模式版本号（v2 起全格式默认输出到黑边，用于从 v1 旧默认平滑迁移且不覆盖后续手动修改）
    #[serde(default)]
    pub schema_version: u32,
    /// 字幕字号缩放倍率（0.5 ~ 5.0，步进 0.05，默认 1.0）
    #[serde(default = "default_scale")]
    pub scale: f64,
    /// 主字幕垂直位置（0 顶部 ~ 130 底部黑边精调，默认 100；文本字幕自动安全上限 100）
    #[serde(default = "default_pos")]
    pub pos: i32,
    /// 次字幕（双语）顶部垂直位置（0 顶部 ~ 100 底部，默认 0；仅在上下分置布局生效）
    #[serde(default = "default_secondary_pos")]
    pub secondary_pos: i32,
    /// 双语字幕布局：top（上下分置顶/底黑边）/ bottom（底部对照主上次下）/ bottom_above（底部对照次上主下）
    #[serde(default = "default_secondary_layout")]
    pub secondary_layout: String,
    /// 次字幕相对主字幕字号缩放比例（0.50 ~ 1.25，步进 0.05，默认 0.85）
    #[serde(default = "default_secondary_scale")]
    pub secondary_scale: f64,
    /// 底部双语对照行距：compact（紧凑）/ normal（标准推荐）/ wide（宽松防多行重叠）
    #[serde(default = "default_secondary_gap")]
    pub secondary_gap: String,
    /// 字幕文字 RGB 颜色（#RRGGBB，默认 #FFFFFF）
    #[serde(default = "default_color")]
    pub color: String,
    /// 文字不透明度（0.4 ~ 1.0，默认 1.0）
    #[serde(default = "default_opacity")]
    pub opacity: f64,
    /// 描边粗细（0.0 ~ 6.0，默认 2.6）
    #[serde(default = "default_border_size")]
    pub border_size: f64,
    /// 阴影偏移（0.0 ~ 5.0，默认 1.5）
    #[serde(default = "default_shadow_offset")]
    pub shadow_offset: f64,
    /// 背景底框不透明度（0.0 关闭 ~ 1.0，默认 0.0）
    #[serde(default = "default_bg_opacity")]
    pub bg_opacity: f64,
    /// 字体加粗（默认 false）
    #[serde(default)]
    pub bold: bool,
    /// 自定义字体族名（空串表示使用随包默认思源黑体）
    #[serde(default)]
    pub font: String,
    /// ASS 渲染模式：scale（推荐）/ no / force / strip / yes
    #[serde(default = "default_ass_override")]
    pub ass_override: String,
    /// SRT / 纯文本字幕输出到黑边（sub-use-margins，默认 true）
    #[serde(default = "default_true")]
    pub use_margins: bool,
    /// ASS 字幕输出到黑边（sub-ass-force-margins，默认 true，保留 \pos 特效画面定位）
    #[serde(default = "default_true")]
    pub ass_force_margins: bool,
    /// PGS 图形字幕输出到黑边（stretch-image-subs-to-screen，默认 true，还原 16:9 蓝光原盘比例）
    #[serde(default = "default_true")]
    pub stretch_image_subs: bool,
    /// PGS 高分屏 1:1 物理原像素锐利映射（默认 true，解决 4K 屏下 vo=gpu-next 双线性拉伸蓝光字幕发糊）
    #[serde(default = "default_true")]
    pub pgs_native_sharp: bool,
}

fn default_scale() -> f64 {
    1.0
}
fn default_pos() -> i32 {
    100
}
fn default_secondary_pos() -> i32 {
    0
}
fn default_secondary_layout() -> String {
    "top".to_string()
}
fn default_secondary_scale() -> f64 {
    0.85
}
fn default_secondary_gap() -> String {
    "normal".to_string()
}
fn default_color() -> String {
    "#FFFFFF".to_string()
}
fn default_opacity() -> f64 {
    1.0
}
fn default_border_size() -> f64 {
    2.6
}
fn default_shadow_offset() -> f64 {
    1.5
}
fn default_bg_opacity() -> f64 {
    0.0
}
fn default_ass_override() -> String {
    "scale".to_string()
}
fn default_true() -> bool {
    true
}

impl Default for SubtitleStyleConfig {
    fn default() -> Self {
        Self {
            schema_version: SUBTITLE_SCHEMA_VERSION,
            scale: default_scale(),
            pos: default_pos(),
            secondary_pos: default_secondary_pos(),
            secondary_layout: default_secondary_layout(),
            secondary_scale: default_secondary_scale(),
            secondary_gap: default_secondary_gap(),
            color: default_color(),
            opacity: default_opacity(),
            border_size: default_border_size(),
            shadow_offset: default_shadow_offset(),
            bg_opacity: default_bg_opacity(),
            bold: false,
            font: String::new(),
            ass_override: default_ass_override(),
            use_margins: true,
            ass_force_margins: true,
            stretch_image_subs: true,
            pgs_native_sharp: true,
        }
    }
}

fn round_step(v: f64, step: f64) -> f64 {
    ((v / step).round() * step * 1000.0).round() / 1000.0
}

fn clamp_step(v: f64, default: f64, lo: f64, hi: f64, step: f64) -> f64 {
    let base = if v.is_finite() { v } else { default };
    round_step(base.clamp(lo, hi), step)
}

fn normalize_hex_color(raw: &str) -> String {
    let trimmed = raw.trim().to_ascii_uppercase();
    let bytes = trimmed.as_bytes();
    if bytes.len() == 7
        && bytes[0] == b'#'
        && bytes[1..].iter().all(|b| b.is_ascii_hexdigit())
    {
        return trimmed;
    }
    default_color()
}

fn normalize_ass_override(raw: &str) -> String {
    match raw.trim().to_ascii_lowercase().as_str() {
        "scale" => "scale".to_string(),
        "no" => "no".to_string(),
        "yes" => "yes".to_string(),
        "force" => "force".to_string(),
        "strip" => "strip".to_string(),
        _ => default_ass_override(),
    }
}

fn normalize_secondary_layout(raw: &str) -> String {
    match raw.trim().to_ascii_lowercase().as_str() {
        "top" => "top".to_string(),
        "bottom" => "bottom".to_string(),
        "bottom_above" => "bottom_above".to_string(),
        _ => default_secondary_layout(),
    }
}

fn normalize_secondary_gap(raw: &str) -> String {
    match raw.trim().to_ascii_lowercase().as_str() {
        "compact" => "compact".to_string(),
        "normal" => "normal".to_string(),
        "wide" => "wide".to_string(),
        _ => default_secondary_gap(),
    }
}

impl SubtitleStyleConfig {
    /// 钳位并归一化所有字段，保证落盘 JSON 与 Lua 侧口径完全一致。
    pub fn sanitized(self) -> Self {
        let migrated = self.schema_version < SUBTITLE_SCHEMA_VERSION;
        Self {
            schema_version: SUBTITLE_SCHEMA_VERSION,
            scale: clamp_step(self.scale, default_scale(), 0.5, 5.0, 0.05),
            pos: self.pos.clamp(0, 130),
            secondary_pos: self.secondary_pos.clamp(0, 100),
            secondary_layout: normalize_secondary_layout(&self.secondary_layout),
            secondary_scale: clamp_step(self.secondary_scale, default_secondary_scale(), 0.5, 1.25, 0.05),
            secondary_gap: normalize_secondary_gap(&self.secondary_gap),
            color: normalize_hex_color(&self.color),
            opacity: clamp_step(self.opacity, default_opacity(), 0.4, 1.0, 0.05),
            border_size: clamp_step(self.border_size, default_border_size(), 0.0, 6.0, 0.1),
            shadow_offset: clamp_step(self.shadow_offset, default_shadow_offset(), 0.0, 5.0, 0.1),
            bg_opacity: clamp_step(self.bg_opacity, default_bg_opacity(), 0.0, 1.0, 0.01),
            bold: self.bold,
            font: self
                .font
                .trim()
                .chars()
                .filter(|&c| c != '\r' && c != '\n')
                .take(80)
                .collect(),
            ass_override: normalize_ass_override(&self.ass_override),
            use_margins: if migrated { true } else { self.use_margins },
            ass_force_margins: if migrated { true } else { self.ass_force_margins },
            stretch_image_subs: if migrated { true } else { self.stretch_image_subs },
            pgs_native_sharp: self.pgs_native_sharp,
        }
    }

    pub fn from_json_str(text: &str) -> Self {
        serde_json::from_str::<Self>(text)
            .map(Self::sanitized)
            .unwrap_or_default()
    }

    pub fn to_json_pretty(&self) -> Result<String, String> {
        let mut s = serde_json::to_string_pretty(&self.clone().sanitized())
            .map_err(|e| format!("序列化字幕配置失败: {e}"))?;
        s.push('\n');
        Ok(s)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn defaults_match_mpv_lua_contract() {
        let cfg = SubtitleStyleConfig::default();
        assert_eq!(cfg.schema_version, SUBTITLE_SCHEMA_VERSION);
        assert_eq!(cfg.scale, 1.0);
        assert_eq!(cfg.pos, 100);
        assert_eq!(cfg.secondary_pos, 0);
        assert_eq!(cfg.secondary_layout, "top");
        assert_eq!(cfg.secondary_scale, 0.85);
        assert_eq!(cfg.secondary_gap, "normal");
        assert_eq!(cfg.color, "#FFFFFF");
        assert_eq!(cfg.opacity, 1.0);
        assert_eq!(cfg.border_size, 2.6);
        assert_eq!(cfg.shadow_offset, 1.5);
        assert_eq!(cfg.bg_opacity, 0.0);
        assert!(!cfg.bold);
        assert_eq!(cfg.font, "");
        assert_eq!(cfg.ass_override, "scale");
        assert!(cfg.use_margins);
        assert!(cfg.ass_force_margins);
        assert!(cfg.stretch_image_subs);
        assert!(cfg.pgs_native_sharp);
    }

    #[test]
    fn sanitize_clamps_out_of_range_and_invalid_values() {
        let raw = SubtitleStyleConfig {
            schema_version: SUBTITLE_SCHEMA_VERSION,
            scale: 9.9,
            pos: -20,
            secondary_pos: 180,
            secondary_layout: "weird_layout".into(),
            secondary_scale: 9.9,
            secondary_gap: "huge".into(),
            color: "invalid".into(),
            opacity: 0.1,
            border_size: -2.0,
            shadow_offset: 99.0,
            bg_opacity: 1.5,
            bold: true,
            font: "  Microsoft YaHei\r\n ".into(),
            ass_override: "weird".into(),
            use_margins: false,
            ass_force_margins: false,
            stretch_image_subs: false,
            pgs_native_sharp: false,
        }
        .sanitized();

        assert_eq!(raw.schema_version, SUBTITLE_SCHEMA_VERSION);
        assert_eq!(raw.scale, 5.0);
        assert_eq!(raw.pos, 0);
        assert_eq!(raw.secondary_pos, 100);
        assert_eq!(raw.secondary_layout, "top");
        assert_eq!(raw.secondary_scale, 1.25);
        assert_eq!(raw.secondary_gap, "normal");
        assert_eq!(raw.color, "#FFFFFF");
        assert_eq!(raw.opacity, 0.4);
        assert_eq!(raw.border_size, 0.0);
        assert_eq!(raw.shadow_offset, 5.0);
        assert_eq!(raw.bg_opacity, 1.0);
        assert_eq!(raw.font, "Microsoft YaHei");
        assert_eq!(raw.ass_override, "scale");
        // v2 用户主动关闭黑边时必须保留关闭状态
        assert!(!raw.use_margins);
        assert!(!raw.ass_force_margins);
        assert!(!raw.stretch_image_subs);
        assert!(!raw.pgs_native_sharp);
    }

    #[test]
    fn v1_legacy_json_migrates_black_bar_defaults_and_preserves_other_fields() {
        let legacy = SubtitleStyleConfig::from_json_str(
            r##"{"scale":1.32,"color":"#ffd54f","assOverride":"force","bgOpacity":0.6,"assForceMargins":false,"stretchImageSubs":false}"##,
        );
        assert_eq!(legacy.schema_version, SUBTITLE_SCHEMA_VERSION);
        assert_eq!(legacy.scale, 1.3);
        assert_eq!(legacy.color, "#FFD54F");
        assert_eq!(legacy.ass_override, "force");
        assert_eq!(legacy.bg_opacity, 0.6);
        assert_eq!(legacy.pos, 100);
        assert!(legacy.use_margins);
        assert!(legacy.ass_force_margins);
        assert!(legacy.stretch_image_subs);

        let serialized = legacy.to_json_pretty().unwrap();
        let reparsed = SubtitleStyleConfig::from_json_str(&serialized);
        assert_eq!(legacy, reparsed);
    }

    #[test]
    fn bottom_bilingual_layout_roundtrips_cleanly() {
        let parsed = SubtitleStyleConfig::from_json_str(
            r##"{"schemaVersion":2,"pos":114,"secondaryLayout":"bottom","secondaryScale":0.8,"secondaryGap":"wide","stretchImageSubs":false,"pgsNativeSharp":false}"##,
        );
        assert_eq!(parsed.pos, 114);
        assert_eq!(parsed.secondary_layout, "bottom");
        assert_eq!(parsed.secondary_scale, 0.8);
        assert_eq!(parsed.secondary_gap, "wide");
        assert!(!parsed.stretch_image_subs);
        assert!(!parsed.pgs_native_sharp);
    }
}
