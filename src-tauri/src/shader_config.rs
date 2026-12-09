//! 着色器持久化配置文件（`anibox-shaders.conf`）解析、治愈与格式化纯函数模块。
//!
//! 解决两类历史问题：
//! 1. 旧版 `lib.rs` 使用 `\\n` 字面量写文件，导致 `glsl-shaders=` 被拼在 `#` 注释同一行，
//!    面板回显与 `fntv_shader.lua` 启动恢复都读不到已保存配置；
//! 2. 运行时皮肤玻璃 shader（`modernz-glass.glsl` / `menu-liquid-glass.glsl`）若被意外固化，
//!    需要自动剔除，避免重启后残留副本导致偏色或反复叠加。

/// 判断某条着色器路径是否属于皮肤动态托管的运行时 UI 玻璃 shader。
pub fn is_runtime_glass_shader(entry: &str) -> bool {
    let lower = entry.trim().replace('\\', "/").to_ascii_lowercase();
    lower.ends_with("modernz-glass.glsl") || lower.ends_with("menu-liquid-glass.glsl")
}

/// 剔除着色器链中的运行时 UI 玻璃 shader，保持其余条目原有顺序。
pub fn strip_runtime_shaders(chain: &str) -> (String, bool) {
    let mut kept: Vec<&str> = Vec::new();
    let mut changed = false;
    for raw_part in chain.split(';') {
        let part = raw_part.trim();
        if part.is_empty() {
            if !raw_part.is_empty() {
                changed = true;
            }
            continue;
        }
        if is_runtime_glass_shader(part) {
            changed = true;
        } else {
            kept.push(part);
        }
    }
    (kept.join(";"), changed)
}

/// 解析 `anibox-shaders.conf` 文本。
/// 返回 `(解析到的链, 是否需要重写治愈)`：
/// - 正常文件：逐行取最后一个 `glsl-shaders=...`
/// - 旧版损坏文件（字面 `\nglsl-shaders=...\n` 拼在注释行尾）：自动容错提取并标记 `needs_heal = true`
/// - 若链中混入运行时玻璃 shader：自动剔除并标记 `needs_heal = true`
pub fn parse_shader_conf(text: &str) -> (Option<String>, bool) {
    let mut found: Option<String> = None;
    let mut needs_heal = false;

    for line in text.lines() {
        let trimmed = line.trim();
        if let Some(rest) = trimmed.strip_prefix("glsl-shaders=") {
            found = Some(rest.trim().to_string());
            continue;
        }
        // 兼容历史版本因 `\\n` 写坏的单行文件：`# ... \nglsl-shaders=...\n`
        if found.is_none() {
            if let Some(idx) = trimmed.find("\\nglsl-shaders=") {
                let rest = &trimmed[idx + "\\nglsl-shaders=".len()..];
                let val = rest.split("\\n").next().unwrap_or("").trim();
                found = Some(val.to_string());
                needs_heal = true;
            }
        }
    }

    match found {
        Some(raw) => {
            let (cleaned, stripped) = strip_runtime_shaders(&raw);
            (Some(cleaned), needs_heal || stripped)
        }
        None => (None, false),
    }
}

/// 生成标准 `anibox-shaders.conf` 持久化内容（使用真实 `\n` 换行）。
pub fn format_shader_conf(chain: &str) -> String {
    let (cleaned, _) = strip_runtime_shaders(chain);
    let cleaned = cleaned.replace(['\r', '\n'], "");
    format!(
        "# AniBox 着色器持久化（设置面板 / 播放器菜单共用；删除本文件即恢复默认）\nglsl-shaders={cleaned}\n"
    )
}

/// 单开关叠加 toggle：若 `frag` 已在链中则移除，否则追加到链尾。
/// 返回 `(新链, 是否为移除)`。
pub fn toggle_shader_fragment(raw: &str, frag: &str) -> (String, bool) {
    let (cleaned, _) = strip_runtime_shaders(raw);
    let target = frag.trim();
    let mut parts: Vec<String> = Vec::new();
    let mut removed = false;
    for part in cleaned.split(';').filter(|s| !s.trim().is_empty()) {
        if part.trim() == target {
            removed = true;
        } else {
            parts.push(part.trim().to_string());
        }
    }
    if !removed && !target.is_empty() {
        parts.push(target.to_string());
    }
    (parts.join(";"), removed)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn format_and_parse_roundtrip_uses_real_newlines() {
        let chain = "~~/shaders/FSRCNNX_x2_8-0-4-1.glsl;~~/shaders/KrigBilateral.glsl";
        let body = format_shader_conf(chain);
        assert!(body.contains("\nglsl-shaders="), "必须使用真实换行符");
        assert!(!body.contains("\\nglsl-shaders="), "不得包含双反斜杠字面 \\n");
        let lines: Vec<&str> = body.lines().collect();
        assert_eq!(lines.len(), 2);
        assert!(lines[0].starts_with('#'));
        assert_eq!(lines[1], format!("glsl-shaders={chain}"));

        let (parsed, heal) = parse_shader_conf(&body);
        assert_eq!(parsed.as_deref(), Some(chain));
        assert!(!heal);
    }

    #[test]
    fn parse_heals_legacy_escaped_newline_bug() {
        let broken = "# AniBox 着色器持久化（设置面板 / 播放器菜单共用；删除本文件即恢复默认）\\nglsl-shaders=~~/shaders/KrigBilateral.glsl\\n";
        let (parsed, heal) = parse_shader_conf(broken);
        assert_eq!(parsed.as_deref(), Some("~~/shaders/KrigBilateral.glsl"));
        assert!(heal, "旧版损坏文件应标记需要治愈重写");

        let broken_empty = "# AniBox 着色器持久化\\nglsl-shaders=\\n";
        let (parsed_empty, heal_empty) = parse_shader_conf(broken_empty);
        assert_eq!(parsed_empty.as_deref(), Some(""));
        assert!(heal_empty);
    }

    #[test]
    fn strips_both_modernz_and_menu_glass_shaders() {
        let dirty = "~~/shaders/KrigBilateral.glsl;C:/cache/modernz-glass.glsl;C:\\cache\\menu-liquid-glass.glsl";
        let (cleaned, stripped) = strip_runtime_shaders(dirty);
        assert_eq!(cleaned, "~~/shaders/KrigBilateral.glsl");
        assert!(stripped);

        let conf = format!("# header\nglsl-shaders={dirty}\n");
        let (parsed, heal) = parse_shader_conf(&conf);
        assert_eq!(parsed.as_deref(), Some("~~/shaders/KrigBilateral.glsl"));
        assert!(heal);
    }

    #[test]
    fn toggle_fragment_adds_and_removes_cleanly() {
        let (c1, r1) = toggle_shader_fragment("", "~~/shaders/KrigBilateral.glsl");
        assert!(!r1);
        assert_eq!(c1, "~~/shaders/KrigBilateral.glsl");

        let (c2, r2) = toggle_shader_fragment(&c1, "~~/shaders/adaptive_sharpen_RT.glsl");
        assert!(!r2);
        assert_eq!(
            c2,
            "~~/shaders/KrigBilateral.glsl;~~/shaders/adaptive_sharpen_RT.glsl"
        );

        let (c3, r3) = toggle_shader_fragment(&c2, "~~/shaders/KrigBilateral.glsl");
        assert!(r3);
        assert_eq!(c3, "~~/shaders/adaptive_sharpen_RT.glsl");
    }
}
