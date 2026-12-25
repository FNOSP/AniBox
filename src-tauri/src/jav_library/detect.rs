//! JAV 番号识别、分类常量、身材提取与评分归一化。

// ───────────────────────── 分类常量（对齐 codes.py） ─────────────────────────

pub const CATEGORY_FC2: &str = "fc2";
pub const CATEGORY_UNCENSORED: &str = "uncensored";
pub const CATEGORY_CENSORED: &str = "censored";
pub const CATEGORY_WESTERN: &str = "western";
pub const CATEGORY_UNKNOWN: &str = "unknown";

pub fn category_label(c: &str) -> &'static str {
    match c {
        CATEGORY_FC2 => "FC2",
        CATEGORY_CENSORED => "有码",
        CATEGORY_UNCENSORED => "无码",
        CATEGORY_WESTERN => "欧美",
        _ => "无番号",
    }
}

/// 是否值得送去刮削（欧美/无番号不进 JAV 库，走正常 TMDB 流程自然落空）
pub fn is_scrapable(category: &str) -> bool {
    matches!(category, CATEGORY_FC2 | CATEGORY_UNCENSORED | CATEGORY_CENSORED)
}

// ───────────────────────── 识别（移植 codes.py） ─────────────────────────

/// 已知片商/系列前缀白名单（照抄 codes.py 的 KNOWN_LABELS 块）。
/// 有码番号只有「标签在白名单里」或「目录名呼应同一番号」才改道 JAV 库，
/// 避免 `OVA-01.mp4` 这类动漫文件被当成番号误伤。
pub(super) const KNOWN_LABELS: &[&str] = &[
    "SSIS", "SONE", "MIDE", "MIDV", "MIFD", "MIMK", "MISM", "MIUM", "MIZD", "MIAA", "MIAE", "MIGD", "MIRD",
    "IPX", "IPZZ", "IPZ", "IPIT", "IPTD",
    "STARS", "STAR", "START",
    "ABP", "ABW", "ABSD",
    "ADN", "ATOM", "AVOP", "AUKG", "AUKS",
    "BAB", "BABP", "BBAN", "BBTU", "BEAUTY", "BF", "BKD", "BLK", "BLOR", "BOKD", "BOKE", "BOBB", "BONY", "CAWD", "CEMD",
    "CHN", "CJOD", "CLOT", "CRNX", "DASD", "DASS", "DLDSS", "DLN", "DOCP", "DPMI", "DPN", "DVAJ", "DVE", "DVRT",
    "EBOD", "EKDV", "EMRZ", "ENKI", "ESDV", "FCDC", "FERA", "FNS", "FONE", "FS", "FSDSS", "FSET", "FTP", "FTHT",
    "GENM", "GESS", "GLOR", "GNAB", "GVG", "HAKU", "HND", "HNDS", "HODV", "HOMA", "HONB", "HSODA", "HTMS", "IBW",
    "IDBD", "IENE", "IESP", "IESM", "JAC", "JAV", "JJBK", "JJDA", "JUL", "JUR", "JURB",
    "KAAG", "KAM", "KAV", "KBI", "KCD", "KDK", "KEB", "KMHR", "KNMB", "KPB", "KPR", "KRV", "KUSE",
    "LOL", "LULU", "MBDD", "MDBK", "MDD", "MDS", "MDTM", "MEYD", "MFC", "MFYD", "MIA", "MKMP", "MMB", "MMTU", "MOBB", "MOGI", "MOPE", "MPD", "MUD", "MUKD", "MUKO", "MVSD",
    "MXGS", "MXSPS", "NEO", "NHDTB", "NHDTA", "NIKM", "NIN", "NKKD", "NNPJ", "NPG", "NPR", "NTK", "NTR", "NTRD",
    "OFJE", "OKS", "OLM", "OMEG", "ONED", "ONGP", "ONIN", "OPPAI", "OYC", "PARM", "PBD", "PGD", "PKPD", "PPPD",
    "PPPE", "PRED", "PRST", "PSD", "PTS", "PXH", "RBK", "RCTD", "RCT", "REBD", "RKI", "RMMA", "RTP", "SAN", "SANA",
    "SCOP", "SDDE", "SDJS", "SDMF", "SDMU", "SDNM", "SDPT", "SGA", "SHKD", "SHN", "SIRO", "SILK", "SKY", "SNIS",
    "SOE", "SORA", "SPAY", "SSND", "SVDVD", "SW", "TAAK", "TAMO", "TCD",
    "TEK", "TEMU", "TKI", "TMEM", "TMRD", "TNOZ", "TPPN", "TRY", "TSUB", "URE", "UZ", "VAGU", "VEC", "VENU", "VNDS",
    "VRTM", "VSPDS", "WAAA", "WANZ", "WNZ", "WSS", "XRW", "XVSR", "YAG", "YMDD", "YRH", "ZEX", "ZMEN", "ZUKO",
    "MKBD", "MKD", "BGN", "BWBD",
    // [lc-1907c] 实测库补充：白名单覆盖不到的现代厂牌
    "SNOS", "MIDV", "FSDSS", "WAAA", "IPIT", "PRED", "CAWD", "DLDSS",
];

/// 动漫/视频附赠文件里常见的「假番号」前缀：形状和有码番号一样，但绝不是 JAV。
pub(super) const NON_JAV_LABELS: &[&str] = &["OVA", "CM", "PV", "NCOP", "NCED", "MAD", "OP", "ED", "SP", "MENU", "TRAILER"];

#[derive(Debug, PartialEq, Clone)]
pub struct Detection {
    pub code: String,
    pub category: &'static str,
    /// 分片段号（0 = 未标）
    pub part: u32,
    /// part 是从文件名显式读出来的（-1/_2/part3/CD2），不是排出来的
    pub part_hint: bool,
    pub matched_by: &'static str,
}

pub(super) struct Res {
    pub(super) media_ext: regex::Regex,
    pub(super) bracket: regex::Regex,
    pub(super) sep: regex::Regex,
    pub(super) start_sep: regex::Regex,
    pub(super) spaces: regex::Regex,
    pub(super) fc2: regex::Regex,
    pub(super) heyzo: regex::Regex,
    pub(super) tokyo_hot: regex::Regex,
    pub(super) tokyo_bare: regex::Regex,
    pub(super) gachi: regex::Regex,
    pub(super) laf: regex::Regex,
    pub(super) unc_num: regex::Regex,
    pub(super) std_code: regex::Regex,
    pub(super) west_date: regex::Regex,
    pub(super) west_hint: regex::Regex,
    pub(super) tail_part: regex::Regex,
    pub(super) tail_letter: regex::Regex,
    pub(super) loose_part: regex::Regex,
    pub(super) padded5: regex::Regex,
    pub(super) cup: regex::Regex,
    pub(super) age: regex::Regex,
    pub(super) height: regex::Regex,
    pub(super) date_ymd: regex::Regex,
    pub(super) field_b: regex::Regex,
    pub(super) anchor_a: regex::Regex,
    pub(super) tags_a: regex::Regex,
    pub(super) noise_span: regex::Regex,
}

pub(super) static RES: std::sync::OnceLock<Res> = std::sync::OnceLock::new();

pub(super) fn rx(p: &str) -> regex::Regex {
    regex::Regex::new(p).expect("jav regex")
}

pub(super) fn res() -> &'static Res {
    RES.get_or_init(|| Res {
        // 双扩展名（.mp4.mp4）逐段剥
        media_ext: rx(r"(?i)\.(mp4|mkv|avi|wmv|mov|ts|m2ts|iso|rmvb|flv|mpg|mpeg|strm|webm|m4v|f4v|vob|3gp|asf|divx|ogm|rm|tp|trp)$"),
        bracket: rx(r"[\[【（(｛{][^\]】）)｝}]*[\]】）)｝}]"),
        sep: rx(r"[\\/|]+"),
        start_sep: rx(r"^[\s\-_.··]+"),
        spaces: rx(r"\s{2,}"),
        // Rust regex 无 lookaround：边界 = 前缀捕获 + 非捕获尾巴（尾巴只影响 end 位置）
        fc2: rx(r"(?:^|[^A-Z0-9])?FC2[\s\-_.]*(?:PPV[\s\-_.]*)?(\d{5,7})(?:$|[^0-9])"),
        heyzo: rx(r"(?:^|[^A-Z0-9])?HEYZO[\s\-_.]*(\d{3,5})(?:$|[^0-9])"),
        tokyo_hot: rx(r"(?:TOKYO[\s\-_.]*HOT|TOKYO-HOT)[\s\-_.]*([NK]?[\s\-_.]?\d{3,5})(?:$|[^0-9])"),
        tokyo_bare: rx(r"(?:^|[^A-Z0-9])TH[\s\-_.]*([NK][\s\-_.]?\d{3,5})(?:$|[^0-9])"),
        gachi: rx(r"(?:^|[^A-Z0-9])?GACHI[\s\-_.]*(\d{3,5})(?:$|[^0-9])"),
        laf: rx(r"(?:^|[^A-Z0-9])?LAF[\s\-_.]*(\d{2,5})(?:$|[^0-9])"),
        unc_num: rx(r"(?:^|[^0-9])(\d{6})[\s\-_.](\d{3})(?:$|[^0-9])"),
        std_code: rx(r"(?:^|[^A-Z0-9])([A-Z]{2,6})[\s\-_.]?(\d{2,5})(?:$|[^0-9])"),
        west_date: rx(r"(?:^|[^0-9])(\d{2})[.\-_](\d{2})[.\-_](\d{2})(?:$|[^0-9])"),
        west_hint: rx(r"XXX|XXP|1080P|2160P|720P|WEB|KTR|RARBG|XXXHD|JAVHD|HEVC|MP4"),
        tail_part: rx(r"^(?:CD|PART|PT|DISC|DISK|VOL|V)?[\s\-_.]*(\d{1,2})$"),
        tail_letter: rx(r"^([A-D])$"),
        loose_part: rx(r"[\s\-_.]+(\d{1,2})$"),
        padded5: rx(r"^([A-Z]{2,6})[\-_.]?00(\d{3})$"),
        cup: rx(r"(?i)(?:^|[^A-Za-z0-9])([A-Za-z])\s*[-－ー]?\s*(?:カップ|CUP|カツプ|罩杯)"),
        age: rx(r"(?:^|[^0-9])(1[89]|[2-5][0-9]|60)\s*(?:歳|才|岁)"),
        height: rx(r"(?:^|[^0-9])(1[3-8][0-9])\s*(?:cm|CM|センチ|公分)"),
        date_ymd: rx(r"(\d{4})[-/.年](\d{1,2})[-/.月](\d{1,2})"),
        // jav321 详情块：`<b>标签</b>: 值<br>`
        field_b: rx(r"(?is)<b>\s*(出演者|出演|ジャンル|類別|メーカー|メーカー名|厂商|片商|配信開始日|発売日|配信日|収録時間)\s*</b>\s*[:：]?\s*(.*?)(?:<br\s*/?>|</p>|$)"),
        anchor_a: rx(r"(?is)<a[^>]*>(.*?)</a>"),
        tags_a: rx(r"(?is)<a[^>]*>"),
        noise_span: rx(r"(?i)\*{2,}[A-Za-z0-9-]+"),
    })
}

/// 去媒体扩展名（容忍 .mp4.mp4 双扩展名，逐段剥）
pub fn strip_media_ext(name: &str) -> String {
    let mut s = name.to_string();
    loop {
        let next = res().media_ext.replace(&s, "").to_string();
        if next == s {
            break;
        }
        s = next;
    }
    s
}

/// 广告前缀 / 括号噪声 / 分隔符清洗，最后统一大写（只影响 ASCII，日文原样）。
pub fn clean_name(raw: &str) -> String {
    let mut s = strip_media_ext(raw);
    // 贪婪删广告前缀：`XXXXX.com@FC2-...` → 取最后一个 @ 之后
    if let Some(i) = s.rfind(['@', '＠']) {
        let ch = s[i..].chars().next().unwrap_or('@');
        s = s[i + ch.len_utf8()..].to_string();
    }
    let s = res().bracket.replace_all(&s, " ");
    let s = s.replace('－', "-");
    let s = res().sep.replace_all(&s, " ");
    let s = res().spaces.replace_all(&s, " ");
    let s = res().start_sep.replace(&s, "");
    s.trim().to_uppercase()
}

/// 匹配结束位置之后找分片段号，返回 (part, 是否显式命中分片规则)。
pub(super) fn split_tail(tail: &str) -> (u32, bool) {
    let t = tail.trim_matches(|c| matches!(c, ' ' | '-' | '_' | '.' | '·'));
    let r = res();
    if let Some(c) = r.tail_part.captures(t) {
        if let Ok(p) = c[1].parse::<u32>() {
            return (p, true);
        }
    }
    if let Some(c) = r.tail_letter.captures(t) {
        // A~D → 1~4
        let b = c[1].as_bytes()[0];
        return ((b - b'A' + 1) as u32, true);
    }
    if let Some(c) = r.loose_part.captures(t) {
        if let Ok(p) = c[1].parse::<u32>() {
            return (p, false);
        }
    }
    (0, false)
}

pub(super) fn detect_fc2(cleaned: &str) -> Option<Detection> {
    let r = res();
    let m = r.fc2.captures(cleaned)?;
    let num = m.get(1)?.as_str().to_string();
    let end = m.get(1)?.end();
    let (part, hint) = split_tail(&cleaned[end..]);
    Some(Detection {
        code: format!("FC2-{num}"),
        category: CATEGORY_FC2,
        part,
        part_hint: hint,
        matched_by: "fc2",
    })
}

pub(super) fn detect_uncensored(cleaned: &str) -> Option<Detection> {
    let r = res();
    let hit = |code: String, cat: &'static str, by: &'static str, end: usize| -> Option<Detection> {
        let (part, hint) = split_tail(&cleaned[end..]);
        Some(Detection { code, category: cat, part, part_hint: hint, matched_by: by })
    };
    if let Some(m) = r.heyzo.captures(cleaned) {
        let g = m.get(1)?;
        return hit(format!("HEYZO-{}", g.as_str()), CATEGORY_UNCENSORED, "heyzo", g.end());
    }
    if let Some(m) = r.tokyo_hot.captures(cleaned) {
        let g = m.get(1)?;
        let inner: String = g.as_str().chars().filter(|c| c.is_ascii_alphanumeric()).collect();
        return hit(format!("TH-{inner}"), CATEGORY_UNCENSORED, "tokyohot", g.end());
    }
    if let Some(m) = r.tokyo_bare.captures(cleaned) {
        let g = m.get(1)?;
        let inner: String = g.as_str().chars().filter(|c| c.is_ascii_alphanumeric()).collect();
        return hit(format!("TH-{inner}"), CATEGORY_UNCENSORED, "tokyohot", g.end());
    }
    if let Some(m) = r.gachi.captures(cleaned) {
        let g = m.get(1)?;
        return hit(format!("GACHI-{}", g.as_str()), CATEGORY_UNCENSORED, "gachi", g.end());
    }
    if let Some(m) = r.laf.captures(cleaned) {
        let g = m.get(1)?;
        return hit(format!("LAF-{}", g.as_str()), CATEGORY_UNCENSORED, "laf", g.end());
    }
    // 素人无码数字番号（加勒比系 123456-001）：中等置信度
    if let Some(m) = r.unc_num.captures(cleaned) {
        let (a, b) = (m.get(1)?.as_str(), m.get(2)?.as_str());
        let end = m.get(2)?.end();
        return hit(format!("{a}-{b}"), CATEGORY_UNCENSORED, "uncensored-numeric", end);
    }
    None
}

pub(super) fn detect_censored(cleaned: &str, folder_norm: &str) -> Option<Detection> {
    let r = res();
    // 只认「白名单标签」或「目录名呼应」两种高置信形态；其余一律不认定 ——
    //  OVA-01 这类动漫文件、BLACKEDRAW.19.01.22 这类欧美日期串形状都像番号，放行就是误伤。
    for m in r.std_code.captures_iter(cleaned) {
        let label = m.get(1)?.as_str();
        let num = m.get(2)?.as_str();
        let end = m.get(2)?.end();
        let code = format!("{label}-{num}");
        let (part, hint) = split_tail(&cleaned[end..]);
        if NON_JAV_LABELS.contains(&label) {
            continue;
        }
        // 放宽的几种高置信形态（白名单覆盖不了现实里的全部厂牌）：
        //   ① 标签在白名单            SONE-123.mp4
        //   ② 目录名呼应同一番号        ROYD-123.mp4（目录 ROYD-123 高清）
        //   ③ 番号开头且剩余部分极短    SNOS-332-UC（-UC/-C 这类无码后缀）
        //   ④ 番号开头且紧跟中日文标题   NMSL-024 婚約者に強○され…（JAV 文件名经典形态）
        // 其余（BLACKEDRAW.19.01.22…、BEAUTIFUL GIRL 123）一律不认定。
        let rest = cleaned[end..].trim();
        let rest_is_suffix = {
            let t = rest.trim_start_matches(['-', '_', ' ', '.']);
            !t.is_empty() && t.chars().count() <= 3 && t.chars().all(|c| c.is_ascii_uppercase())
        };
        let rest_starts_cjk = rest
            .chars()
            .next()
            .map(|c| ('\u{4e00}'..='\u{9fff}').contains(&c) || ('\u{3040}'..='\u{30ff}').contains(&c))
            .unwrap_or(false);
        let known = KNOWN_LABELS.contains(&label);
        let echo = !folder_norm.is_empty() && folder_norm.contains(&code.replace('-', ""));
        let bare = m.get(0).map(|g| g.start() == 0).unwrap_or(false)
            && (rest.is_empty() || rest_is_suffix || rest_starts_cjk);
        if known || echo || bare {
            let det = Detection {
                code,
                category: CATEGORY_CENSORED,
                part,
                part_hint: hint,
                matched_by: if known {
                    "std-label"
                } else if echo {
                    "std-echo"
                } else {
                    "std-bare"
                },
            };
            return Some(det);
        }
    }
    None
}

pub(super) fn detect_western(cleaned: &str) -> Option<Detection> {
    let r = res();
    if r.west_date.is_match(cleaned) || r.west_hint.is_match(cleaned) {
        return Some(Detection {
            code: cleaned.to_string(),
            category: CATEGORY_WESTERN,
            part: 0,
            part_hint: false,
            matched_by: "western-date",
        });
    }
    None
}

/// 从文件名（可附带所在目录名）识别番号。认不出 → None（走正常 TMDB 流程）。
pub fn detect(name: &str, folder: &str) -> Option<Detection> {
    let cleaned = clean_name(name);
    if cleaned.is_empty() {
        return None;
    }
    let folder_norm = normalize_key(folder);
    if let Some(d) = detect_fc2(&cleaned).or_else(|| detect_uncensored(&cleaned)) {
        return Some(d);
    }
    if let Some(d) = detect_censored(&cleaned, &folder_norm) {
        return Some(d);
    }
    detect_western(&cleaned)
}

/// 唯一键：归一化去分隔符，避免 "SONE-123" / "sone_123" 重复入库。
pub fn code_key(code: &str) -> String {
    code.chars().filter(|c| c.is_ascii_alphanumeric()).collect::<String>().to_uppercase()
}

/// 无番号条目的稳定键：U + md5(标题)（对齐 JAVCloudHub 的 _make_unknown_key）。
/// 同一文件反复扫描得到同一个 key，不会凭空多出一堆重复条目。
pub fn unknown_key(title: &str) -> String {
    format!("U{:032x}", md5::compute(title.as_bytes()))
}

pub(super) fn normalize_key(s: &str) -> String {
    s.chars().filter(|c| c.is_ascii_alphanumeric()).collect::<String>().to_uppercase()
}

/// 补零番号的备选：SDMM-00201 → SDMM-201（只在「五位且 00 开头」时摘零）。
pub fn alt_code(code: &str) -> Option<String> {
    let up = code.to_uppercase();
    let c = res().padded5.captures(&up)?;
    Some(format!("{}-{}", &c[1], &c[2]))
}

// ───────────────────────── 身材信息（移植 physique.py，纯本地正则） ─────────────────────────

/// 从若干段文本里抠 {cup, age, height}；先命中的赢（标题里的数字是片方自己标的卖点）。
pub fn extract_physique(texts: &[&str]) -> (String, u32, u32) {
    let r = res();
    let mut cup = String::new();
    let mut age = 0u32;
    let mut height = 0u32;
    for t in texts {
        let t = t.trim();
        if t.is_empty() {
            continue;
        }
        if cup.is_empty() {
            if let Some(c) = r.cup.captures(t) {
                cup = c[1].to_uppercase();
            }
        }
        if age == 0 {
            if let Some(c) = r.age.captures(t) {
                age = c[1].parse().unwrap_or(0);
            }
        }
        if height == 0 {
            if let Some(c) = r.height.captures(t) {
                height = c[1].parse().unwrap_or(0);
            }
        }
    }
    (cup, age, height)
}

/// 站点评分归一（移植 rating.py）：≤5 视为 5 分制 ×2；≤10 原样；>10 当百分制 ÷10。
#[allow(dead_code)]
pub fn rating_to_ten(v: f64) -> f64 {
    if v <= 0.0 {
        return 0.0;
    }
    let out = if v <= 5.0 {
        v * 2.0
    } else if v <= 10.0 {
        v
    } else {
        v / 10.0
    };
    (out * 10.0).round() / 10.0
}

