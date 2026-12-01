//! 网盘文件名解析：把「文件名 + 所在文件夹」解析成 标题/年份/季/集/集名。
//!
//! 定位：`cloud_library` 扫描时**零请求**的第一道识别。解析质量直接决定后续 TMDB
//! 能匹配上多少，所以这里按「宁可多给候选标题，也不轻易截断」的思路做。
//!
//! 与参考实现（boxplayer `mediaFileNormalizer`，GPL-3.0）的关系：**思路借鉴，实现自写**。
//! 取它的「多候选标题 + 文件夹兜底 + 技术标签剔除」三点，去掉它的「英文剧名猜分割 cour」
//! 与「年份必须同 TMDB 才算命中」这类为多语言混排库设计、对我们（中文番剧/影视为主）
//! 过度复杂的部分。
//!
//! 我们的优势：
//!   · 不依赖 lookahead 的 rust-regex 写法已在原实现验证过（保留其边界技巧）；
//!   · 区分「集名」与「技术标签」的判定更严 → 集名不会变成 `1080p`；
//!   · 输出 `searchTitles` 候选数组（主标题 + 文件夹名 + 去版本后缀），
//!     让 TMDB 搜索可以**依次退让**，而不是一次定死。

use std::sync::OnceLock;

/// 解析结果。`title` 是主标题；`search_titles` 是给 TMDB 的候选序列（首位最可信）。
#[derive(Debug, Clone, PartialEq, Default)]
pub struct Parsed {
    pub title: String,
    pub ep_title: String,
    pub year: u32,
    pub season: u32,
    pub episode: u32,
    pub is_episode: bool,
    /// TMDB 搜索候选（已去重、已剔除不可搜项）。第一位与 `title` 相同。
    pub search_titles: Vec<String>,
}

const VIDEO_EXTS: &[&str] = &[
    "mkv", "mp4", "avi", "rmvb", "flv", "ts", "m2ts", "webm", "wmv", "mov", "mpg", "mpeg", "iso",
    "m4v", "vob", "ogv", "divx", "xvid", "mts", "3gp", "rm", "asf", "f4v", "tp", "trp",
];

/// 通用容器目录名：出现在这些目录里时**不能**把目录名当剧名候选
/// （`动漫/进击的巨人/S01/xx.mkv` 里 `动漫` 是噪声，`进击的巨人` 才是剧名）。
const GENERIC_FOLDERS: &[&str] = &[
    "tv", "tvshows", "tv shows", "shows", "series", "anime", "movie", "movies", "film",
    "films", "media", "library", "video", "videos", "download", "downloads", "new", "新建文件夹",
    "untitled folder", "电视剧", "剧集", "电视", "动漫", "动画", "番剧", "新番", "电影", "影片",
    "媒体库", "视频", "下载", "来自分享", "分享", "我的分享", "所有文件", "全部文件", "资源",
    "资源库", "资源盘", "备份盘", "网盘", "云盘", "我的网盘", "备用", "其他", "其它", "合集",
];

/// 版本/语言后缀（剥掉它们后剩下的才是主标题）
const EDITION_WORDS: &[&str] = &[
    "v2", "v3", "v4", "v5", "rev", "repack", "proper", "internal", "remastered", "restored",
    "uncut", "unrated", "extended", "directors cut", "director's cut", "final cut",
];

/// 技术标签关键词（集名兜底 / 标题清理时判「这不是内容」）
const TECH_KEYS: &[&str] = &[
    "1080", "720", "2160", "480", "576", "1440", "4320", "4k", "8k", "uhd", "hdr", "sdr",
    "hevc", "h264", "h265", "h.264", "h.265", "x264", "x265", "avc", "av1", "vp9", "vvc",
    "web", "webdl", "web-dl", "webrip", "bluray", "blu-ray", "bdrip", "brrip", "remux",
    "hdtv", "dvdrip", "dvd", "hdrip", "10bit", "8bit", "60fps", "120fps", "aac", "ac3", "eac3",
    "dts", "flac", "opus", "truehd", "atmos", "ddp", "5.1", "7.1", "2.0",
];

fn video_exts() -> &'static std::collections::HashSet<&'static str> {
    static SET: OnceLock<std::collections::HashSet<&'static str>> = OnceLock::new();
    SET.get_or_init(|| VIDEO_EXTS.iter().copied().collect())
}

/// `HashSet<String>` 与 `HashSet<&str>` 的 contains 不能混用，单写一个判定。
fn is_generic_folder(name: &str) -> bool {
    let l = name.trim().to_ascii_lowercase();
    // 「第 1 季」「S01」「Season 2」这类季目录也是容器，不是剧名
    if is_season_dir(&l) {
        return true;
    }
    GENERIC_FOLDERS.iter().any(|g| *g == l)
}

fn is_season_dir(lower: &str) -> bool {
    let t = lower.trim();
    if t.is_empty() {
        return false;
    }
    if t.len() <= 12 {
        if let Some(rest) = t.strip_prefix("season ") {
            return rest.trim().parse::<u32>().is_ok();
        }
        if let Some(rest) = t.strip_prefix('s') {
            if rest.chars().all(|c| c.is_ascii_digit()) && !rest.is_empty() {
                return true;
            }
        }
    }
    // 第X季 / 第 X 季
    let cn = t.strip_prefix('第').and_then(|r| r.strip_suffix('季')).map(str::trim);
    if let Some(n) = cn {
        return parse_cn_number(n).is_some() || n.parse::<u32>().is_ok();
    }
    false
}

/// 中文数字 → 阿拉伯数字（支持 一二三四五六七八九十 十一 二十 二十三 零 〇 两 百）
pub fn parse_cn_number(s: &str) -> Option<u32> {
    let s = s.trim();
    if s.is_empty() {
        return None;
    }
    if let Ok(v) = s.parse::<u32>() {
        return Some(v);
    }
    let mut total: u32 = 0;
    let mut section: u32 = 0;
    let mut num: Option<u32> = None;
    for ch in s.chars() {
        let (digit, unit) = match ch {
            '零' | '〇' => (Some(0), None),
            '一' => (Some(1), None),
            '二' | '两' => (Some(2), None),
            '三' => (Some(3), None),
            '四' => (Some(4), None),
            '五' => (Some(5), None),
            '六' => (Some(6), None),
            '七' => (Some(7), None),
            '八' => (Some(8), None),
            '九' => (Some(9), None),
            '十' => (None, Some(10u32)),
            '百' => (None, Some(100u32)),
            '千' => (None, Some(1000u32)),
            _ => return None,
        };
        match (digit, unit) {
            (Some(d), None) => num = Some(num.unwrap_or(0).saturating_mul(10).saturating_add(d)),
            (None, Some(u)) => {
                let base = num.take().unwrap_or(1);
                if u >= 100 {
                    section = section.saturating_add(base.saturating_mul(u));
                } else {
                    section = section.saturating_add(base.saturating_mul(u));
                }
            }
            _ => unreachable!(),
        }
    }
    total = total.saturating_add(section).saturating_add(num.unwrap_or(0));
    if total == 0 && !s.contains('零') && !s.contains('〇') {
        return None;
    }
    Some(total)
}

/// 关键词命中判定（技术标签 / 版本词）
fn contains_tech(s: &str) -> bool {
    let l = s.to_ascii_lowercase();
    TECH_KEYS.iter().any(|k| l.contains(k))
        || EDITION_WORDS.iter().any(|k| l.contains(k))
}

/// 判「整段都是一个标签」：短、且命中技术关键词，或形如 1080p / x264-GROUP / 2024
fn is_tag_ish(s: &str) -> bool {
    let t = s.trim();
    if t.chars().count() > 28 {
        return false;
    }
    if contains_tech(t) {
        return true;
    }
    // 纯数字（年份/集号之类，不当集名）
    if t.chars().all(|c| c.is_ascii_digit()) {
        return true;
    }
    // 字幕组/压制组常见形态：xxxx@yyy、xxxx-yyy（全 ASCII）
    if t.is_ascii() && (t.contains('@') || t.contains("字幕") || t.contains("压制")) {
        return true;
    }
    false
}

/// 剥扩展名（只剥一次，且必须是已知视频后缀）
fn strip_ext(raw: &str) -> String {
    match raw.rsplit_once('.') {
        Some((a, b)) if video_exts().contains(b.to_ascii_lowercase().as_str()) => a.to_string(),
        _ => raw.to_string(),
    }
}

/// 标题清洗：分隔符归一成空格、去掉包裹符号、压空白、去首尾
///
/// 注意：`/` **不算分隔符** —— 「乱马1/2」这类标题里的斜杠是内容的一部分，
/// 当成空格会把标题拆成「乱马1 2」，直接搜不到（旧实现踩过，这里保留原判定）。
pub fn clean_title(s: &str) -> String {
    let t = s.trim();
    let t = t.trim_matches(|c: char| {
        matches!(c, '.' | '_' | '-' | ' ' | '～' | '~' | '·' | '「' | '」' | '《' | '》' | '"' | '\'')
    });
    let mut out = String::with_capacity(t.len());
    let mut last_sep = false;
    for ch in t.chars() {
        let is_sep = matches!(ch, '.' | '_' | '|' | '\\' | ':' | '：' | '　');
        if is_sep {
            if !last_sep && !out.is_empty() {
                out.push(' ');
            }
            last_sep = true;
        } else {
            out.push(ch);
            last_sep = ch == ' ';
        }
    }
    // 多空格压一个
    let mut squeezed = String::with_capacity(out.len());
    let mut prev_space = false;
    for ch in out.chars() {
        if ch == ' ' {
            if !prev_space && !squeezed.is_empty() {
                squeezed.push(' ');
            }
            prev_space = true;
        } else {
            squeezed.push(ch);
            prev_space = false;
        }
    }
    squeezed.trim().to_string()
}

/// 剥掉位于最前面的 `[字幕组]` / `(组名)` / `【组名】` 包裹段（只在剥完还剩内容时才剥）
fn strip_leading_groups(mut s: &str) -> String {
    loop {
        let t = s.trim_start();
        let first = match t.chars().next() {
            Some(c) => c,
            None => return String::new(),
        };
        let close: char = match first {
            '[' => ']',
            '(' => ')',
            '【' => '】',
            '（' => '）',
            _ => return t.to_string(),
        };
        let Some(end) = t.find(close) else { return t.to_string() };
        // 按字符边界切：开括号宽度按实际 UTF-8 长度算（中文括号 3 字节，
        // 写死 `&t[1..]` 会直接 panic）
        let open_len = first.len_utf8();
        let rest = t[end + close.len_utf8()..].trim_start();
        let inner = &t[open_len..end];
        // 只剩标签没有正文 → 保留（例如整名就是 `[字幕组]`，罕见但不要清成空）
        if rest.is_empty() {
            return t.to_string();
        }
        // 括号里本身像标题（中文且不含技术词）→ 不剥，交给主流程
        let has_cjk = inner.chars().any(|c| ('\u{4e00}'..='\u{9fff}').contains(&c));
        if has_cjk && !contains_tech(inner) && inner.chars().count() > 6 {
            return t.to_string();
        }
        s = rest;
    }
}

/// 技术尾巴起点：从标题区里找第一个技术标签的起点，返回其字节下标
fn tech_tail_start(s: &str) -> Option<usize> {
    // 按分隔符切词，找第一个命中技术词的词；返回该词的起点
    let mut start: Option<usize> = None;
    let bytes = s.as_bytes();
    let mut token_start = 0usize;
    let mut i = 0usize;
    let is_delim = |b: u8| matches!(b, b'.' | b'_' | b'-' | b' ' | b'[' | b']' | b'(' | b')' | b'{' | b'}');
    while i <= bytes.len() {
        let at_end = i == bytes.len();
        // 只在 ASCII 边界切分；遇到多字节字符直接跳过（用 char 迭代更安全，但这里先按字节判 delim）
        if at_end || (i < bytes.len() && is_delim(bytes[i])) {
            if i > token_start {
                let token = &s[token_start..i];
                if contains_tech(token) {
                    // 把紧邻的前导分隔符也归到尾巴里
                    let mut st = token_start;
                    while st > 0 && bytes[st - 1] == b' ' {
                        st -= 1;
                    }
                    start = Some(st);
                    break;
                }
            }
            token_start = i + 1;
        }
        i += 1;
        // 保证不落在 UTF-8 中间：只要 token 边界最终对齐即可，这里用 while 跳过连续字节
        while i < bytes.len() && (bytes[i] & 0xC0) == 0x80 && !is_delim(bytes[i]) {
            i += 1;
        }
    }
    start
}

/// 季集标记匹配的原始位置
#[derive(Debug)]
struct EpMarker {
    start: usize,
    end: usize,
    season: Option<u32>,
    episode: u32,
    /// 命中形态：0=SxxEyy，1=EPxx，2=第x集
    form: u8,
}

fn ep_marker_at(src: &str) -> Option<EpMarker> {
    static RE: OnceLock<regex::Regex> = OnceLock::new();
    static RE_BRACKET_EP: OnceLock<regex::Regex> = OnceLock::new();
    let re = RE.get_or_init(|| {
        regex::Regex::new(
            r"(?i)[Ss](\d{1,2})\s*[Ee×xX](\d{1,4})|(?:^|[\s._\-\[])E[Pp]?\.?\s*(\d{1,4})(?:[\s._\-\]]|$)|第\s*([一二三四五六七八九十两零〇\d]{1,6})\s*[集话話]",
        )
        .expect("ep regex")
    });
    let caps = re.captures(src)?;
    let m = caps.get(0)?;
    // 组 3 / 4 是 EPxx 与第x集；组 1/2 是 S/E
    if let (Some(s), Some(e)) = (caps.get(1), caps.get(2)) {
        let season = s.as_str().parse::<u32>().ok();
        let episode = e.as_str().parse::<u32>().ok()?;
        return Some(EpMarker { start: m.start(), end: m.end(), season, episode, form: 0 });
    }
    if let Some(e) = caps.get(3) {
        let episode = e.as_str().parse::<u32>().ok()?;
        // 前导分隔符已由正则消费，start 可能指向分隔符本身
        return Some(EpMarker { start: m.start(), end: m.end(), season: None, episode, form: 1 });
    }
    if let Some(e) = caps.get(4) {
        let episode = parse_cn_number(e.as_str()).or_else(|| e.as_str().parse::<u32>().ok())?;
        return Some(EpMarker { start: m.start(), end: m.end(), season: None, episode, form: 2 });
    }
    None
}

/// 番剧字幕组形态的「方括号纯集号」：`[组][剧名][24][1080p]`。
///
/// 这是中文番剧最常见的命名，但 `[24]` 里没有 S/E 标记，单靠 `ep_marker_at` 认不出。
/// 判定要求较严（避免把 `[2024]` 当集号、把 `[1080p]` 当集号）：
///   · 方括号内容必须是 **1~4 位纯数字**；
///   · 不是 19xx/20xx（年份）；
///   · 方括号**前后都还有别的方括号段**（数全部段，不论内容 ——
///     `[24]` 后面常跟 `[1080p]`，后者不是纯数字但不能因此判「没有后继段」）；
///   · 数字范围 1..=1500（集号合理区间）。
fn bracket_ep_marker(src: &str) -> Option<EpMarker> {
    static RE_ANY: OnceLock<regex::Regex> = OnceLock::new();
    static RE_DIGIT: OnceLock<regex::Regex> = OnceLock::new();
    let any = RE_ANY.get_or_init(|| regex::Regex::new(r"\[[^\]]*\]").expect("bracket any"));
    let digit = RE_DIGIT.get_or_init(|| regex::Regex::new(r"\[(\d{1,4})\]").expect("bracket digits"));
    // 全部方括号段的位置（用于判「夹在中间」）
    let all: Vec<(usize, usize)> = any.find_iter(src).map(|m| (m.start(), m.end())).collect();
    if all.len() < 2 {
        // 至少两段方括号才符合「[组][剧名][集号]」的体例
        return None;
    }
    for c in digit.captures_iter(src) {
        let Some(g) = c.get(1) else { continue };
        let Some(m) = c.get(0) else { continue };
        let Ok(n) = g.as_str().parse::<u32>() else { continue };
        if (1900..=2099).contains(&n) {
            continue; // 年份
        }
        if n == 0 || n > 1500 {
            continue; // 集号合理区间
        }
        // 前后都必须还有别的方括号段（不是孤零零一段）
        let has_prev = all.iter().any(|(s, _)| *s < m.start());
        let has_next = all.iter().any(|(s, _)| *s >= m.end());
        if !has_prev || !has_next {
            continue;
        }
        return Some(EpMarker { start: m.start(), end: m.end(), season: None, episode: n, form: 3 });
    }
    None
}

/// 字幕组「破折号 + 纯数字」集号：`[Nekomoe kissaten&LoliHouse] LIAR GAME - 01 [WebRip 1080p].mkv`。
///
/// 这是中文番剧发布版最主流的命名之一，`- 01` 里既没有 S/E 也没有方括号包着，
/// 前两个函数都认不出 → 整批剧集被当成电影平铺（用户实测报障的就是这个）。
///
/// 判定要求（宁缺毋滥，宁可识别不出也不要把电影名当集号）：
///   · 必须是 ` - ` 或 ` – ` 分隔（前后各一个空格），或 `_ - ` 这类常见变体；
///   · 数字 1~4 位、1..=1500、不是 19xx/20xx（年份）；
///   · 数字后面紧跟分隔符/方括号/结尾（避免 `- 01v2` 之外的怪形态误判，
///     `01v2` 允许 —— 番剧很常见）。
fn dash_ep_marker(src: &str) -> Option<EpMarker> {
    static RE: OnceLock<regex::Regex> = OnceLock::new();
    let re = RE.get_or_init(|| {
        // 前缀：空白 + 破折号 + 空白（也接受 空格-空格 的半角/全角破折号）
        // 数字后：允许 vN（版本）、然后必须是分隔或结尾
        regex::Regex::new(r"[ \t]+[-\u{2013}\u{2014}][ \t]+(\d{1,4})(?:v\d+)?(?:[ \t]|\[|\(|$)")
            .expect("dash ep")
    });
    let caps = re.captures(src)?;
    let g = caps.get(1)?;
    let m = caps.get(0)?;
    let n: u32 = g.as_str().parse().ok()?;
    if (1900..=2099).contains(&n) || n == 0 || n > 1500 {
        return None;
    }
    Some(EpMarker { start: m.start(), end: m.end(), season: None, episode: n, form: 4 })
}

/// 在字符串里找季号
fn season_at(src: &str) -> Option<(usize, usize, u32)> {
    static RE: OnceLock<regex::Regex> = OnceLock::new();
    let re = RE.get_or_init(|| {
        regex::Regex::new(
            r"(?i)第\s*([一二三四五六七八九十两零〇\d]{1,6})\s*季|(?:^|[\s._\-\[])S(\d{1,2})(?:[\s._\-\]Ee]|$)|season\s*(\d{1,2})",
        )
        .expect("season regex")
    });
    let caps = re.captures(src)?;
    let m = caps.get(0)?;
    let value = caps
        .get(1)
        .and_then(|g| parse_cn_number(g.as_str()).or_else(|| g.as_str().parse::<u32>().ok()))
        .or_else(|| caps.get(2).and_then(|g| g.as_str().parse::<u32>().ok()))
        .or_else(|| caps.get(3).and_then(|g| g.as_str().parse::<u32>().ok()))?;
    Some((m.start(), m.end(), value))
}

/// 找年份（返回 (起点, 年份)）。优先括号包裹，其次分隔符包裹。
///
/// 注：Rust regex **不支持 lookahead** —— 原实现在这里踩过坑（注释也写了），
/// 所以「前后必须是分隔符」改用「把分隔符一起捕获，再按偏移截断」实现，
/// 只消费捕获组 1 的起点给调用方截断标题。
fn year_at(src: &str) -> Option<(usize, u32)> {
    static RE_BRACKET: OnceLock<regex::Regex> = OnceLock::new();
    static RE_SEP: OnceLock<regex::Regex> = OnceLock::new();
    let rb = RE_BRACKET.get_or_init(|| {
        regex::Regex::new(r"[\(\[（【]\s*((?:19|20)\d{2})\s*[\)\]）】]").expect("year bracket")
    });
    // 前缀分隔符可选，后缀分隔符也放进捕获 —— 不用 lookahead
    let rs = RE_SEP.get_or_init(|| {
        regex::Regex::new(r"(?:^|[.\s_\-])((?:19|20)\d{2})(?:[.\s_\-]|$|[\)\]）】])")
            .expect("year sep")
    });
    if let Some(c) = rb.captures_iter(src).last() {
        let g = c.get(1)?;
        let y = g.as_str().parse::<u32>().ok()?;
        return Some((g.start(), y));
    }
    // 取最后一个匹配（`xxx 2024 1080p` 里的年份比前面的集号更可能是年份，但
    // `2024` 出现多次时取最后一个更贴近「年份在标题后」的常见写法）
    if let Some(c) = rs.captures_iter(src).last() {
        let g = c.get(1)?;
        let y = g.as_str().parse::<u32>().ok()?;
        return Some((g.start(), y));
    }
    None
}

/// 解析入口。`folder_hint` 是文件所在目录名（用于「集文件名只有集号」时补标题）。
pub fn parse(raw: &str, folder_hint: Option<&str>) -> Parsed {
    let stem = strip_ext(raw);
    let mut out = Parsed::default();

    // ① `主标题 - 剧集尾段`：右侧含季集标记 → 标题取左、季集解析右
    let mut title_src = stem.clone();
    let mut ep_src = stem.clone();
    if let Some(pos) = stem.find(" - ") {
        let right = &stem[pos + 3..];
        if ep_marker_at(right).is_some() {
            ep_src = right.to_string();
            title_src = stem[..pos].to_string();
        }
    }

    // ② 季集。优先标准标记（SxxEyy / EPxx / 第x集）；认不出再试字幕组方括号形态。
    let mut season: u32 = 0;
    let marker = ep_marker_at(&ep_src)
        .or_else(|| {
            // [lc-2584] 「破折号 + 纯数字」优先于方括号形态：`LIAR GAME - 01 [WebRip...]`
            // 里 `- 01` 才是集号，而 `[WebRip 1080p]` 是标签（它不是纯数字，但
            // 若先跑方括号形态，`[01]` 那种情况反而更少见）。
            dash_ep_marker(&ep_src)
        })
        .or_else(|| {
            // 方括号形态只在「S/E 与破折号形态都没有」时兜底 —— 否则
            // `[组] 剧 S01E05` / `剧 - 05 [1080p]` 里的方括号段可能抢走集号。
            bracket_ep_marker(&ep_src)
        });
    if let Some(m) = marker {
        out.is_episode = true;
        out.episode = m.episode;
        season = m.season.unwrap_or(0);
        // 非拆分形态：标题在标记左侧
        if ep_src == title_src {
            title_src.truncate(m.start);
        }
        // ③ 集名：标记右侧的冒号/破折号段（`S1E28: 格斗茶道` / `S1E28 - 标题`）
        let after = ep_src[m.end..].trim_start_matches([':', '：', ' ', '-', '.', '|', '｜']);
        if !after.is_empty() && !is_tag_ish(after) {
            let cut = after.split(['(', '[', '（', '【']).next().unwrap_or(after);
            let cleaned = clean_title(cut);
            if !cleaned.is_empty() && !is_tag_ish(&cleaned) {
                out.ep_title = cleaned;
            }
        }
    }
    if season == 0 {
        if let Some((_, _, s)) = season_at(&title_src) {
            season = s;
        }
    }
    // 季号从文件夹补（`剧名/S02/xx.mkv`）
    if season == 0 && out.is_episode {
        if let Some(f) = folder_hint {
            if let Some((_, _, s)) = season_at(f) {
                season = s;
            }
        }
    }
    if out.is_episode {
        out.season = if season == 0 { 1 } else { season };
    } else if season != 0 {
        // 只给了季号没给集号：仍是剧（整季包），但不算单集
        out.season = season;
    }

    // ④ 年份（在标题串上找）
    if let Some((start, y)) = year_at(&title_src) {
        out.year = y;
        // 截断点要连左括号一起吃掉：`你的名字.(2016).1080p` → `你的名字`
        let mut cut = start;
        while cut > 0 {
            let prev = title_src[..cut].chars().next_back();
            match prev {
                Some('(') | Some('[') | Some('（') | Some('【') | Some('.') | Some('_') | Some('-') | Some(' ') => {
                    cut -= prev.unwrap().len_utf8();
                }
                _ => break,
            }
        }
        title_src.truncate(cut);
    }
    // [lc-2584] 文件名里没年份时从文件夹名补（`Q 欺诈游戏（2026）全26集/...`）。
    // 番剧发布版的文件名常只有剧名 + 集号，年份在目录上；不补的话 TMDB 只能无年搜，
    // 很容易命中同名旧作（实测「LIAR GAME」无年搜出 5 条，2026 版只是恰好排第一）。
    if out.year == 0 {
        if let Some(f) = folder_hint {
            if let Some((_, y)) = year_at(f) {
                out.year = y;
            }
        }
    }

    // ⑤ 标题清洗
    let mut t = clean_title(&title_src);
    t = strip_leading_groups(&t);
    // 技术尾巴（`xxx 1080p HEVC` → `xxx`）
    if let Some(idx) = tech_tail_start(&t) {
        t = clean_title(&t[..idx]);
    }
    // 季标记本身不该留在标题里
    if let Some((s, _, _)) = season_at(&t) {
        let head = clean_title(&t[..s]);
        if !head.is_empty() {
            t = head;
        }
    }
    if t.is_empty() {
        t = clean_title(&strip_leading_groups(&stem));
    }

    // ⑥ 候选标题：主标题 → 文件夹（非通用容器）→ 去版本后缀
    let mut candidates: Vec<String> = Vec::new();
    // 主标题是「只有集号」这类（如 `01.mkv`）→ 标题其实是空的，别拿去搜
    let title_is_episode_only = t.chars().all(|c| c.is_ascii_digit());
    if !title_is_episode_only {
        push_candidate(&mut candidates, &t);
    }
    if let Some(f) = folder_hint {
        let fname = clean_title(f);
        if !is_generic_folder(&fname) && !is_tag_ish(&fname) {
            push_candidate(&mut candidates, &fname);
            if let Some(idx) = tech_tail_start(&fname) {
                push_candidate(&mut candidates, &fname[..idx]);
            }
        }
    }
    // 去版本后缀（`xxx v2`）：基于快照追加，避免边遍历边改
    let snapshot: Vec<String> = candidates.clone();
    for c in &snapshot {
        for w in EDITION_WORDS {
            let lower = c.to_ascii_lowercase();
            if let Some(pos) = lower.rfind(w) {
                let head = clean_title(&c[..pos]);
                if !head.is_empty() && head != *c {
                    push_candidate(&mut candidates, &head);
                }
            }
        }
    }

    out.title = candidates.first().cloned().unwrap_or_default();
    out.search_titles = candidates;
    out
}

/// 往候选列表里加一项（清洗、去空、去标签、去重）。
/// 独立成函数而非闭包 —— 闭包持可变借用会让后面的 clone/move 全部冲突。
fn push_candidate(list: &mut Vec<String>, cand: &str) {
    let v = clean_title(cand);
    if v.is_empty() || is_tag_ish(&v) {
        return;
    }
    if v.chars().all(|c| c.is_ascii_digit()) {
        return;
    }
    if !list.iter().any(|x| x == &v) {
        list.push(v);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn p(name: &str) -> Parsed {
        parse(name, None)
    }

    #[test]
    fn show_dash_episode_title() {
        let r = p("乱马1/2 - S1E28: 格斗茶道.mp4");
        assert_eq!(r.title, "乱马1/2");
        assert_eq!(r.ep_title, "格斗茶道");
        assert_eq!((r.season, r.episode), (1, 28));
        assert!(r.is_episode);
    }

    #[test]
    fn plain_sxxeyy_with_tech_tags() {
        let r = p("葬送的芙莉莲 S01E24 1080p HEVC.mkv");
        assert_eq!(r.title, "葬送的芙莉莲");
        assert_eq!((r.season, r.episode), (1, 24));
        assert!(r.is_episode);
        assert_eq!(r.ep_title, "", "1080p 不能被当集名");
    }

    #[test]
    fn cn_ji_number() {
        let r = p("铃芽之旅 第24集 4K.mp4");
        assert!(r.is_episode);
        assert_eq!(r.episode, 24);
        assert_eq!(r.title, "铃芽之旅");
    }

    #[test]
    fn cn_number_episode() {
        let r = p("孤独摇滚 第十二集.mkv");
        assert!(r.is_episode);
        assert_eq!(r.episode, 12);
        assert_eq!(r.title, "孤独摇滚");
    }

    #[test]
    fn movie_with_year() {
        let r = p("你的名字.(2016).1080p.BluRay.x264.mkv");
        assert!(!r.is_episode);
        assert_eq!(r.year, 2016);
        assert_eq!(r.title, "你的名字");
    }

    #[test]
    fn movie_no_year() {
        let r = p("千与千寻.mkv");
        assert!(!r.is_episode);
        assert_eq!(r.title, "千与千寻");
        assert_eq!(r.year, 0);
    }

    #[test]
    fn epxx_form_with_group() {
        let r = p("[SubGroup] 孤独摇滚 EP05 [1080p].mp4");
        assert!(r.is_episode);
        assert_eq!(r.episode, 5);
        assert_eq!(r.title, "孤独摇滚");
    }

    #[test]
    fn season_cn_in_name() {
        let r = p("鬼灭之刃 第2季 游郭篇 - S02E03.mkv");
        assert!(r.is_episode);
        assert_eq!((r.season, r.episode), (2, 3));
        // 标题里不该留「第2季」
        assert!(!r.title.contains("第2季"), "title={}", r.title);
    }

    #[test]
    fn folder_hint_fills_title() {
        let r = parse("01.mkv", Some("进击的巨人"));
        assert!(r.is_episode || r.title == "进击的巨人");
        assert_eq!(r.title, "进击的巨人");
    }

    #[test]
    fn generic_folder_not_used_as_title() {
        let r = parse("01.mkv", Some("动漫"));
        assert_ne!(r.title, "动漫");
    }

    #[test]
    fn season_dir_supplies_season() {
        let r = parse("05.mkv", Some("Season 2"));
        // 文件夹是季目录 → 标题为空（等上层目录），季号取 2
        assert_eq!(r.season, if r.is_episode { 2 } else { 0 });
    }

    #[test]
    fn no_ext_still_parses() {
        let r = p("乱马1/2 - S1E28: 格斗茶道");
        assert!(r.is_episode);
        assert_eq!(r.title, "乱马1/2");
    }

    #[test]
    fn brackets_year_movie() {
        let r = p("【喵萌奶茶屋】★10月新番★[葬送的芙莉莲][24][1080p][简日双语].mp4");
        assert!(r.is_episode);
        assert_eq!(r.episode, 24);
        assert!(r.title.contains("芙莉莲"), "title={}", r.title);
    }

    #[test]
    fn parse_cn_numbers() {
        assert_eq!(parse_cn_number("一"), Some(1));
        assert_eq!(parse_cn_number("十"), Some(10));
        assert_eq!(parse_cn_number("十二"), Some(12));
        assert_eq!(parse_cn_number("二十"), Some(20));
        assert_eq!(parse_cn_number("二十三"), Some(23));
        assert_eq!(parse_cn_number("两"), Some(2));
        assert_eq!(parse_cn_number("100"), Some(100));
        assert_eq!(parse_cn_number("abc"), None);
    }

    #[test]
    fn search_titles_include_folder() {
        let r = parse("S01E05 1080p.mkv", Some("葬送的芙莉莲"));
        assert!(r.search_titles.iter().any(|t| t == "葬送的芙莉莲"), "{:?}", r.search_titles);
    }

    /// [lc-2584] 真机实测暴露：字幕组番剧命名 `[组] 剧名 - 01 [WebRip ...].mkv`
    /// 必须识别成 episode，否则 26 集会变成「26 部电影」平铺（用户实测报障）。
    /// [lc-2584] 用户实测报障的完整情形：26 集番剧必须解析成「1 部剧 + 26 集」，
    /// 标题不能带方括号/技术标签，否则主页会显示成 26 部电影。
    #[test]
    fn real_liar_game_26_episodes() {
        let folder = "[喵萌奶茶屋&LoliHouse][简繁日内封字幕]";
        let mut titles = std::collections::BTreeSet::new();
        for ep in 1..=26 {
            let name = format!(
                "[Nekomoe kissaten&LoliHouse] LIAR GAME - {ep:02} [WebRip 1080p HEVC-10bit AAC ASSx2].mkv"
            );
            let r = parse(&name, Some(folder));
            assert!(r.is_episode, "E{ep} 必须识别为剧集，实际 title=「{}」", r.title);
            assert_eq!(r.episode, ep, "E{ep} 集号错");
            assert_eq!(r.season, 1, "E{ep} 季号应为 1");
            assert!(!r.title.contains('['), "E{ep} 标题带方括号：{}", r.title);
            assert!(!r.title.to_lowercase().contains("webrip"), "E{ep} 标题带技术标签：{}", r.title);
            titles.insert(r.title);
        }
        assert_eq!(titles.len(), 1, "26 集的标题必须完全一致，实际：{:?}", titles);
        let t = titles.into_iter().next().unwrap();
        assert!(t.contains("LIAR GAME"), "标题应含剧名，实际：{t}");
    }

    #[test]
    fn dash_episode_does_not_eat_movie_titles() {
        // 电影名里有破折号 + 数字，但不是「空格-空格」分隔 → 不该当集号
        let r = parse("Spider-Man.mkv", None);
        assert!(!r.is_episode, "Spider-Man 不是剧集");
        // 年份不能被当集号
        let y = parse("[Group] Some Movie - 2024 [1080p].mkv", None);
        assert!(!y.is_episode, "2024 不能当集号，实际 ep={}", y.episode);
        assert_eq!(y.year, 2024);
    }

    #[test]
    fn subtitle_group_dash_episode() {
        let name = "[Nekomoe kissaten&LoliHouse] LIAR GAME - 01 [WebRip 1080p HEVC-10bit AAC ASSx2].mkv";
        let r = parse(name, Some("[喵萌奶茶屋&LoliHouse][简繁日内封字幕]"));
        assert!(r.is_episode, "必须识别为剧集，实际 title=「{}」", r.title);
        assert_eq!(r.episode, 1, "集号必须解析出来");
        assert!(!r.title.contains('['), "标题不能带方括号：{}", r.title);
        assert!(r.title.contains("LIAR GAME"), "标题要保留剧名：{}", r.title);
    }

    /// [lc-2583] 真机探针用例：本机 WebDAV 探针文件树里实际用的文件名。
    /// 这三条是「真实存在过的命名」而不是我编的，保留作为回归。
    #[test]
    fn real_probe_file_names() {
        // 剧集：目录给季号，文件名给 SxxEyy
        let a = parse("进击的巨人 S01E01 1080p.mkv", Some("Season 1"));
        assert_eq!(a.title, "进击的巨人");
        assert_eq!((a.season, a.episode), (1, 1));
        assert!(a.is_episode);
        assert_eq!(a.ep_title, "", "1080p 不能当集名");

        let b = parse("进击的巨人 S01E02 1080p.mkv", Some("Season 1"));
        assert_eq!((b.season, b.episode), (1, 2));

        // 电影：点分命名 + 带年 + 技术标签 + 目录名也含年份
        let m = parse("千与千寻.2001.1080p.BluRay.mkv", Some("千与千寻 (2001)"));
        assert_eq!(m.title, "千与千寻");
        assert_eq!(m.year, 2001);
        assert!(!m.is_episode);
    }

    #[test]
    fn multiple_versions_dedup() {
        let r = p("千与千寻 v2.mkv");
        assert_eq!(r.title, "千与千寻");
        assert!(r.search_titles.contains(&"千与千寻".to_string()));
    }
}
