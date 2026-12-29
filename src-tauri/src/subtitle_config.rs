//! 桌面端 MPV 字幕调节持久化配置（`anibox-subtitle.json`）模型与纯校验模块。
//!
//! 与 `tools/mpv-scripts/anibox_subtitle.lua` 共用同一份配置文件：
//!   `%APPDATA%\com.anibox.app\anibox-subtitle.json`（Linux/macOS 为对应 `app_data_dir`）。
//! 桌面端「设置 > 字幕」保存后写入本文件，若 mpv 正在播放则通过 IPC 发送
//! `["script-message-to", "anibox_subtitle", "reload-config"]` 实现秒级热更新。

use serde::{Deserialize, Serialize};

pub const SUBTITLE_CONFIG_FILE: &str = "anibox-subtitle.json";

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct SubtitleStyleConfig {
    /// 字幕字号缩放倍率（0.5 ~ 2.5，步进 0.05，默认 1.0）
    #[serde(default = "default_scale")]
    pub scale: f64,
    /// 主字幕垂直位置（0 顶部 ~ 100 底部，默认 100）
    #[serde(default = "default_pos")]
    pub pos: i32,
    /// 次字幕（双语）垂直位置（0 顶部 ~ 100 底部，默认 0）
    #[serde(default = "default_secondary_pos")]
    pub secondary_pos: i32,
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
    /// ASS 字幕输出到黑边（sub-ass-force-margins，默认 false）
    #[serde(default)]
    pub ass_force_margins: bool,
    /// PGS 图形字幕输出到黑边（stretch-image-subs-to-screen，默认 false）
    #[serde(default)]
    pub stretch_image_subs: bool,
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
            scale: default_scale(),
            pos: default_pos(),
            secondary_pos: default_secondary_pos(),
            color: default_color(),
            opacity: default_opacity(),
            border_size: default_border_size(),
            shadow_offset: default_shadow_offset(),
            bg_opacity: default_bg_opacity(),
            bold: false,
            font: String::new(),
            ass_override: default_ass_override(),
            use_margins: true,
            ass_force_margins: false,
            stretch_image_subs: false,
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

impl SubtitleStyleConfig {
    /// 钳位并归一化所有字段，保证落盘 JSON 与 Lua 侧口径完全一致。
    pub fn sanitized(self) -> Self {
        Self {
            scale: clamp_step(self.scale, default_scale(), 0.5, 2.5, 0.05),
            pos: self.pos.clamp(0, 100),
            secondary_pos: self.secondary_pos.clamp(0, 100),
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
            use_margins: self.use_margins,
            ass_force_margins: self.ass_force_margins,
            stretch_image_subs: self.stretch_image_subs,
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
        assert_eq!(cfg.scale, 1.0);
        assert_eq!(cfg.pos, 100);
        assert_eq!(cfg.secondary_pos, 0);
        assert_eq!(cfg.color, "#FFFFFF");
        assert_eq!(cfg.opacity, 1.0);
        assert_eq!(cfg.border_size, 2.6);
        assert_eq!(cfg.shadow_offset, 1.5);
        assert_eq!(cfg.bg_opacity, 0.0);
        assert!(!cfg.bold);
        assert_eq!(cfg.font, "");
        assert_eq!(cfg.ass_override, "scale");
        assert!(cfg.use_margins);
        assert!(!cfg.ass_force_margins);
        assert!(!cfg.stretch_image_subs);
    }

    #[test]
    fn sanitize_clamps_out_of_range_and_invalid_values() {
        let raw = SubtitleStyleConfig {
            scale: 9.9,
            pos: -20,
            secondary_pos: 180,
            color: "invalid".into(),
            opacity: 0.1,
            border_size: -2.0,
            shadow_offset: 99.0,
            bg_opacity: 1.5,
            bold: true,
            font: "  Microsoft YaHei\r\n ".into(),
            ass_override: "weird".into(),
            use_margins: false,
            ass_force_margins: true,
            stretch_image_subs: true,
        }
        .sanitized();

        assert_eq!(raw.scale, 2.5);
        assert_eq!(raw.pos, 0);
        assert_eq!(raw.secondary_pos, 100);
        assert_eq!(raw.color, "#FFFFFF");
        assert_eq!(raw.opacity, 0.4);
        assert_eq!(raw.border_size, 0.0);
        assert_eq!(raw.shadow_offset, 5.0);
        assert_eq!(raw.bg_opacity, 1.0);
        assert_eq!(raw.font, "Microsoft YaHei");
        assert_eq!(raw.ass_override, "scale");
    }

    #[test]
    fn partial_json_deserializes_with_defaults_and_roundtrips() {
        let parsed = SubtitleStyleConfig::from_json_str(
            r##"{"scale":1.32,"color":"#ffd54f","assOverride":"force","bgOpacity":0.6}"##,
        );
        assert_eq!(parsed.scale, 1.3);
        assert_eq!(parsed.color, "#FFD54F");
        assert_eq!(parsed.ass_override, "force");
        assert_eq!(parsed.bg_opacity, 0.6);
        assert_eq!(parsed.pos, 100);
        assert!(parsed.use_margins);

        let serialized = parsed.to_json_pretty().unwrap();
        let reparsed = SubtitleStyleConfig::from_json_str(&serialized);
        assert_eq!(parsed, reparsed);
    }
}
