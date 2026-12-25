//! JAV 媒体库数据结构、持久化存储与扫描分流。

use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashSet};
use std::path::PathBuf;
use super::detect::*;

// ───────────────────────── 存储（jav-library.json，与 cloud-library 同构） ─────────────────────────

/// 扫描分流用的原始文件候选（cloud_library 收集，本模块判类）
#[derive(Clone, Debug)]
pub struct JavCandidate {
    pub file_id: String,
    pub parent: String,
    pub name: String,
    pub size: u64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct JavFile {
    pub provider: String,
    pub file_id: String,
    pub name: String,
    #[serde(default)]
    pub size: u64,
    #[serde(default)]
    pub part: u32,
}

/// 单条 JAV 条目（一部片一条，分片挂 files）
#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(rename_all = "camelCase")]
pub struct JavEntry {
    pub code: String,
    pub code_key: String,
    pub category: String,
    /// 0 待刮削 | 1 已刮削 | 2 失败
    #[serde(default)]
    pub status: i32,
    #[serde(default)]
    pub title: String,
    /// 预留：AI 汉化标题（后续接 AniBox 既有链路）
    #[serde(default)]
    pub title_zh: String,
    #[serde(default)]
    pub actors: Vec<String>,
    #[serde(default)]
    pub tags: Vec<String>,
    #[serde(default)]
    pub release_date: String,
    #[serde(default)]
    pub studio: String,
    #[serde(default)]
    pub series: String,
    #[serde(default)]
    pub summary: String,
    #[serde(default)]
    pub runtime: u32,
    #[serde(default)]
    pub director: String,
    #[serde(default)]
    pub rating: f64,
    #[serde(default)]
    pub votes: u32,
    /// 用户自己打的分（1~10，0=没打）。和站点评分分两列，重刮不抹口味
    #[serde(default)]
    pub user_rating: f64,
    #[serde(default)]
    pub cup: String,
    #[serde(default)]
    pub age: u32,
    #[serde(default)]
    pub height: u32,
    /// library-covers/ 里的封面文件名（经 /__cover/ 协议展示）
    #[serde(default)]
    pub cover: String,
    #[serde(default)]
    pub cover_url: String,
    #[serde(default)]
    pub attempts: u32,
    #[serde(default)]
    pub last_error: String,
    #[serde(default)]
    pub updated_at_ms: u64,
    #[serde(default)]
    pub files: Vec<JavFile>,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(rename_all = "camelCase")]
pub struct JavLib {
    pub provider: String,
    #[serde(default)]
    pub scanned_at_ms: u64,
    #[serde(default)]
    pub entries: Vec<JavEntry>,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
pub(super) struct JavStore {
    #[serde(default)]
    pub(super) libs: Vec<JavLib>,
}

pub(super) fn lib_path() -> Option<PathBuf> {
    crate::cloud::app_data_dir().map(|d| d.join("jav-library.json"))
}

pub(super) fn load_store() -> JavStore {
    let Some(p) = lib_path() else { return JavStore::default() };
    let Ok(s) = std::fs::read_to_string(p) else { return JavStore::default() };
    serde_json::from_str(&s).unwrap_or_default()
}

pub(super) fn save_store(st: &JavStore) -> Result<(), String> {
    let Some(p) = lib_path() else { return Err("app_data_dir 未初始化".into()) };
    if let Some(dir) = p.parent() {
        std::fs::create_dir_all(dir).map_err(|e| format!("创建配置目录失败: {e}"))?;
    }
    let s = serde_json::to_string_pretty(st).map_err(|e| format!("序列化 JAV 库失败: {e}"))?;
    std::fs::write(&p, s).map_err(|e| format!("写 JAV 库失败: {e}"))
}

pub(super) fn now_ms() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

/// 自然序：数字段按数值比较（"SONE-123-2" 排在 "SONE-123" 之后）
pub(super) fn natkey(s: &str) -> Vec<(u64, String)> {
    let mut out = Vec::new();
    let mut cur = String::new();
    let mut cur_digit = false;
    for ch in s.chars().chain(std::iter::once('\0')) {
        let d = ch.is_ascii_digit();
        if !cur.is_empty() && d != cur_digit {
            if cur_digit {
                out.push((cur.parse().unwrap_or(u64::MAX), String::new()));
            } else {
                out.push((u64::MAX, cur.to_lowercase()));
            }
            cur.clear();
        }
        cur_digit = d;
        if ch != '\0' {
            cur.push(ch);
        }
    }
    out
}

/// 扫描分流：把候选文件分成（留在正常库的下标）与（改道 JAV 的下标 + 识别结果）。
///
/// 改道门槛（宁缺毋滥）：
///   · FC2 / 无码番号：形状本身就强，直接改道；
///   · 有码番号：标签在白名单里，或目录名呼应同一番号 ——
///     `OVA-01.mp4` 这类动漫文件形状一样但绝不是 JAV，不放行；
///   · 欧美 / 无番号：留在正常库（TMDB 刮不到就显示原名，属「个人视频」自然态）。
pub fn split_candidates(cands: &[JavCandidate]) -> (Vec<usize>, Vec<(usize, Detection)>) {
    let mut normal = Vec::new();
    let mut jav = Vec::new();
    for (i, c) in cands.iter().enumerate() {
        match detect(&c.name, &c.parent) {
            Some(d) if is_scrapable(d.category) => {
                let ok = d.category != CATEGORY_CENSORED || d.matched_by != "std-echo" || {
                    // std-echo 已经要求目录呼应，detect 内部把关；这里恒放行
                    true
                };
                if ok {
                    jav.push((i, d));
                } else {
                    normal.push(i);
                }
            }
            _ => normal.push(i),
        }
    }
    (normal, jav)
}

/// 把改道文件按番号归组、排段号并入库。
///
/// `full=false`（断点续扫）时只合并本批，已有条目原样保留；
/// `full=true`（整库重扫）时以本批为准重建（已刮削的元数据按 code_key 保留）。
pub fn ingest_scan(
    provider: &str,
    cands: &[JavCandidate],
    matched: &[(usize, Detection)],
    replace: bool,
    merge: bool,
) -> Result<usize, String> {
    if matched.is_empty() && replace {
        // 整库重扫但一个番号都没有：清空该盘的 JAV 库
        let mut st = load_store();
        st.libs.retain(|l| l.provider != provider);
        save_store(&st)?;
        return Ok(0);
    }
    if matched.is_empty() {
        return Ok(load_store().libs.iter().find(|l| l.provider == provider).map(|l| l.entries.len()).unwrap_or(0));
    }
    // 分组：code_key → [(candidate, detection)]；合并分片关闭时每个文件自成条目
    //（key 加文件后缀，条目 code 不变但互不合并）
    let mut groups: BTreeMap<String, Vec<(JavCandidate, Detection)>> = BTreeMap::new();
    for (i, d) in matched {
        let Some(c) = cands.get(*i) else { continue };
        let base = if d.category == CATEGORY_UNKNOWN {
            unknown_key(&d.code)
        } else {
            code_key(&d.code)
        };
        let key = if merge { base } else { format!("{}~{}", base, code_key(&c.file_id)) };
        groups.entry(key).or_default().push((c.clone(), d.clone()));
    }

    let mut st = load_store();
    let pos = if let Some(i) = st.libs.iter().position(|l| l.provider == provider) {
        i
    } else {
        st.libs.push(JavLib { provider: provider.to_string(), ..Default::default() });
        st.libs.len() - 1
    };

    // 排段号：显式线索优先，无线索的补最小空闲段号（同批内结果稳定）
    let mut built: Vec<JavEntry> = Vec::new();
    for (key, mut files) in groups {
        files.sort_by(|a, b| natkey(&a.0.name).cmp(&natkey(&b.0.name)));
        let mut used: HashSet<u32> = HashSet::new();
        let mut parts: Vec<u32> = Vec::new();
        for (c, d) in &files {
            if d.part_hint && d.part > 0 && used.insert(d.part) {
                parts.push(d.part);
            } else {
                parts.push(0);
            }
            let _ = c;
        }
        let mut next = 1u32;
        for p in parts.iter_mut() {
            if *p == 0 {
                while !used.insert(next) {
                    next += 1;
                }
                *p = next;
            }
        }
        let jf: Vec<JavFile> = files
            .iter()
            .zip(parts.iter())
            .map(|((c, _), p)| JavFile {
                provider: provider.to_string(),
                file_id: c.file_id.clone(),
                name: c.name.clone(),
                size: c.size,
                part: *p,
            })
            .collect();
        let (code, category) = {
            let d0 = &files[0].1;
            (d0.code.clone(), d0.category)
        };
        let mut entry = JavEntry {
            code,
            code_key: key,
            category: category.to_string(),
            files: jf,
            updated_at_ms: now_ms(),
            ..Default::default()
        };
        // 已有条目：保留刮削元数据，仅更新文件清单
        if let Some(prev) = st.libs[pos].entries.iter().find(|e| e.code_key == entry.code_key) {
            entry.title = prev.title.clone();
            entry.title_zh = prev.title_zh.clone();
            entry.actors = prev.actors.clone();
            entry.tags = prev.tags.clone();
            entry.release_date = prev.release_date.clone();
            entry.studio = prev.studio.clone();
            entry.series = prev.series.clone();
            entry.summary = prev.summary.clone();
            entry.runtime = prev.runtime;
            entry.director = prev.director.clone();
            entry.rating = prev.rating;
            entry.votes = prev.votes;
            entry.cup = prev.cup.clone();
            entry.age = prev.age;
            entry.height = prev.height;
            entry.cover = prev.cover.clone();
            entry.cover_url = prev.cover_url.clone();
            entry.status = prev.status;
            entry.attempts = prev.attempts;
            entry.last_error = prev.last_error.clone();
        }
        entry.files.sort_by_key(|f| f.part);
        built.push(entry);
    }

    if replace {
        st.libs[pos].entries = built;
    } else {
        for e in built {
            match st.libs[pos].entries.iter().position(|x| x.code_key == e.code_key) {
                Some(i) => st.libs[pos].entries[i] = e,
                None => st.libs[pos].entries.push(e),
            }
        }
    }
    let n = st.libs[pos].entries.len();
    save_store(&st)?;
    Ok(n)
}

