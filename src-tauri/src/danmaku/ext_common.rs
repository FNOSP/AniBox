//! 外部平台弹幕源（腾讯 / 爱奇艺 / 优酷）共用纯函数：
//! 标题归一化、季号/集号解析、带长度比例惩罚的相似度、HTML 转义与 XML 写盘。

use regex::Regex;
use std::io::Write;
use std::path::Path;
use std::sync::OnceLock;

pub const UA_CHROME: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
pub const ACCEPT_SIM: f64 = 0.75;

const FILLER: &[&str] = &[
    "高清", "1080p", "720p", "480p", "4k", "合集", "全集", "更新", "熟肉", "生肉",
    "国语", "日语", "中字", "双语", "中配", "粤配", "tv版", "完整版", "未删减", "蓝光", "bd",
];

#[derive(Debug, Clone)]
pub struct DmItem {
    pub t: f64,
    pub mode: i32,
    pub color: u32,
    pub text: String,
}

pub fn html_escape(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for c in s.chars() {
        match c {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            '\'' => out.push_str("&#39;"),
            _ => out.push(c),
        }
    }
    out
}

pub fn strip_html_tags(s: &str) -> String {
    static RE: OnceLock<Regex> = OnceLock::new();
    let re = RE.get_or_init(|| Regex::new(r"<[^>]+>").unwrap());
    re.replace_all(s, "").to_string()
}

pub fn strip_episode_suffix(s: &str) -> String {
    static RE_MID: OnceLock<Regex> = OnceLock::new();
    static RE_END: OnceLock<Vec<Regex>> = OnceLock::new();
    let re_mid = RE_MID.get_or_init(|| {
        Regex::new(r"^(.*?)第\s*[\d一二三四五六七八九十]+\s*[集话期回](\s|$)").unwrap()
    });
    if let Some(c) = re_mid.captures(s) {
        if let Some(head) = c.get(1) {
            let h = head.as_str().trim();
            if !h.is_empty() {
                return h.to_string();
            }
        }
    }
    let ends = RE_END.get_or_init(|| {
        vec![
            Regex::new(r"第\s*\d+\s*[集话期回]$").unwrap(),
            Regex::new(r"第\s*[一二三四五六七八九十]+\s*[集话期回]$").unwrap(),
            Regex::new(r"(?i)ep?\s*\d+$").unwrap(),
            Regex::new(r"\s+\d+$").unwrap(),
        ]
    });
    let mut t = s.trim().to_string();
    for re in ends {
        let next = re.replace(&t, "").trim().to_string();
        if !next.is_empty() && next != t {
            t = next;
        }
    }
    t
}

pub fn strip_season_suffix(s: &str) -> String {
    static RE1: OnceLock<Regex> = OnceLock::new();
    static RE2: OnceLock<Regex> = OnceLock::new();
    let r1 = RE1.get_or_init(|| Regex::new(r"\s*第\s*[\d一二三四五六七八九十]+\s*[季部期]\s*$").unwrap());
    let r2 = RE2.get_or_init(|| Regex::new(r"(?i)\s*season\s*\d+\s*$").unwrap());
    let t = r1.replace(s, "");
    r2.replace(&t, "").trim().to_string()
}

pub fn norm_title(t: &str) -> String {
    static RE_PUNCT: OnceLock<Regex> = OnceLock::new();
    let re_p = RE_PUNCT.get_or_init(|| {
        Regex::new(r#"[\s\-_—–·・:：!！?？,，.。'"“”‘’()（）\[\]【】]"#).unwrap()
    });
    let mut s = strip_html_tags(t).to_lowercase();
    for f in FILLER {
        s = s.replace(f, "");
    }
    re_p.replace_all(&s, "").to_string()
}

pub fn norm_title_for_match(t: &str) -> String {
    let cleaned = strip_html_tags(t);
    norm_title(&strip_episode_suffix(cleaned.trim()))
}

fn lcs_ratio(a: &str, b: &str) -> f64 {
    let ac: Vec<char> = a.chars().collect();
    let bc: Vec<char> = b.chars().collect();
    let (m, n) = (ac.len(), bc.len());
    if m == 0 || n == 0 {
        return 0.0;
    }
    let mut prev = vec![0u32; n + 1];
    let mut best = 0u32;
    for i in 1..=m {
        let mut diag = 0u32;
        for j in 1..=n {
            let tmp = prev[j];
            if ac[i - 1] == bc[j - 1] {
                prev[j] = diag + 1;
                if prev[j] > best {
                    best = prev[j];
                }
            } else {
                prev[j] = 0;
            }
            diag = tmp;
        }
    }
    (2.0 * best as f64) / ((m + n) as f64)
}

pub fn title_sim(a: &str, b: &str) -> f64 {
    let x = norm_title_for_match(a);
    let y = norm_title_for_match(b);
    if x.is_empty() || y.is_empty() {
        return 0.0;
    }
    if x == y {
        return 1.0;
    }
    let xs = norm_title_for_match(&strip_season_suffix(&strip_html_tags(a)));
    let ys = norm_title_for_match(&strip_season_suffix(&strip_html_tags(b)));
    if !xs.is_empty() && xs == ys {
        return 0.9;
    }
    let lx = x.chars().count();
    let ly = y.chars().count();
    let long = lx.max(ly) as f64;
    let short = lx.min(ly) as f64;
    let ratio = if short > 0.0 { long / short } else { f64::INFINITY };
    let penalty = if ratio <= 1.3 {
        1.0
    } else if ratio <= 1.8 {
        0.85
    } else if ratio <= 2.5 {
        0.6
    } else {
        0.35
    };
    if x.contains(&y) || y.contains(&x) {
        return 0.95 * penalty;
    }
    lcs_ratio(&x, &y) * penalty
}

fn cn_digit(c: char) -> u32 {
    match c {
        '一' => 1, '二' => 2, '三' => 3, '四' => 4, '五' => 5,
        '六' => 6, '七' => 7, '八' => 8, '九' => 9, '十' => 10,
        _ => 0,
    }
}

pub fn parse_season(t: &str) -> u32 {
    static R1: OnceLock<Regex> = OnceLock::new();
    static R2: OnceLock<Regex> = OnceLock::new();
    static R3: OnceLock<Regex> = OnceLock::new();
    let r1 = R1.get_or_init(|| Regex::new(r"第\s*(\d+)\s*[季部期]").unwrap());
    let r2 = R2.get_or_init(|| Regex::new(r"第\s*([一二三四五六七八九十])\s*[季部期]").unwrap());
    let r3 = R3.get_or_init(|| Regex::new(r"(?i)season\s*(\d+)").unwrap());
    if let Some(c) = r1.captures(t) {
        return c[1].parse().unwrap_or(0);
    }
    if let Some(c) = r2.captures(t) {
        return c[1].chars().next().map(cn_digit).unwrap_or(0);
    }
    if let Some(c) = r3.captures(t) {
        return c[1].parse().unwrap_or(0);
    }
    0
}

pub fn parse_episode(t: &str) -> i64 {
    static R1: OnceLock<Regex> = OnceLock::new();
    static R2: OnceLock<Regex> = OnceLock::new();
    static R3: OnceLock<Regex> = OnceLock::new();
    let r1 = R1.get_or_init(|| Regex::new(r"第\s*(\d+)\s*[集话期回]").unwrap());
    let r2 = R2.get_or_init(|| Regex::new(r"第\s*([一二三四五六七八九十]+)\s*[集话期回]").unwrap());
    let r3 = R3.get_or_init(|| Regex::new(r"(?i)ep?\s*(\d+)").unwrap());
    if let Some(c) = r1.captures(t) {
        return c[1].parse().unwrap_or(0);
    }
    if let Some(c) = r2.captures(t) {
        let cn = &c[1];
        let chars: Vec<char> = cn.chars().collect();
        if chars == ['十'] {
            return 10;
        }
        if chars.first() == Some(&'十') && chars.len() == 2 {
            return (10 + cn_digit(chars[1])) as i64;
        }
        if chars.last() == Some(&'十') && chars.len() == 2 {
            return (cn_digit(chars[0]).max(1) * 10) as i64;
        }
        if chars.len() == 3 && chars[1] == '十' {
            return (cn_digit(chars[0]).max(1) * 10 + cn_digit(chars[2])) as i64;
        }
        if chars.len() == 1 {
            return cn_digit(chars[0]) as i64;
        }
    }
    if let Some(c) = r3.captures(t) {
        return c[1].parse().unwrap_or(0);
    }
    0
}

/// 以流式缓冲写盘生成 `<danmaku>` XML（避免单次超大 String 内存峰值）。
pub fn write_dm_xml(out: &str, items: &[DmItem]) -> std::io::Result<i64> {
    let p = Path::new(out);
    if let Some(dir) = p.parent() {
        if !dir.as_os_str().is_empty() && !dir.exists() {
            std::fs::create_dir_all(dir)?;
        }
    }
    let file = std::fs::File::create(p)?;
    let mut w = std::io::BufWriter::with_capacity(64 * 1024, file);
    w.write_all(b"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<danmaku>\n")?;
    for d in items {
        let escaped = html_escape(&d.text);
        writeln!(
            w,
            "<d p=\"{:.2},{},25,{},0,0,0\">{}</d>",
            d.t, d.mode, d.color, escaped
        )?;
    }
    w.write_all(b"</danmaku>\n")?;
    w.flush()?;
    Ok(items.len() as i64)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn title_sim_handles_episode_and_length_penalty() {
        assert!((title_sim("狂飙", "狂飙第1集") - 1.0).abs() < 1e-6);
        assert!(title_sim("进击的巨人", "无敌巨鲨大战进击巨人") < ACCEPT_SIM);
        assert!((title_sim("庆余年", "庆余年 第二季") - 0.9).abs() < 1e-6);
    }

    #[test]
    fn parse_season_and_episode() {
        assert_eq!(parse_season("庆余年 第二季"), 2);
        assert_eq!(parse_season("鬼灭之刃 Season 3"), 3);
        assert_eq!(parse_episode("狂飙第12集"), 12);
        assert_eq!(parse_episode("第二十三话"), 23);
    }
}
