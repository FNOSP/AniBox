//! [lc-2574] 统一来源抽象：把「哪里来的文件」收敛成一层。
//!
//! 现状（改造前）：
//!   · 网盘 —— `cloud::cloud_list(app, provider, fid, cursor)`
//!   · WebDAV —— `webdav::webdav_list(account_id, path)`（无游标）
//!   · 媒体服务器 —— `emby::media_server_list(id, parent_id, item_type)`
//!   · 本地 —— 无（AniBox 不做本地媒体库）
//!
//! 四套签名、四套错误语义，扫描器（`cloud_library`）只能写死网盘那一条，
//! 于是 WebDAV / Emby 的内容永远进不了网盘库 —— 这正是「入口很多但用不了」的根因。
//!
//! 本模块只做**适配**，不重写任何 provider 实现（对应 boxplayer `SourceDriver`
//! 的收敛思路，但我们不改动既有模块的公开契约，避免牵连已验证的播放链路）。
//! 加工方式：
//!   1. 定义 `SourceKind`（网盘 / WebDAV / 媒体服务器）；
//!   2. 所有来源统一出 `SourceEntry`（fileId/name/isDir/size/kind）；
//!   3. `list_source` 按 kind 分派，把各家的原生响应**归一成同一个形状**；
//!   4. 扫描器只调 `list_source`，不再关心来源类型。

use serde_json::{json, Value};
use tauri::AppHandle;

/// 来源类型。序列化用 snake_case，前端与库索引都用它区分。
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SourceKind {
    /// 网盘（115 / 夸克 / 百度 / 阿里 / 123 / 光鸭）
    Cloud,
    /// WebDAV（含 AList 这类以 WebDAV 暴露的）
    Webdav,
    /// 媒体服务器（Emby / Jellyfin）
    MediaServer,
}

impl SourceKind {
    /// 从「来源 id 前缀」判定类型。约定：
    ///   · `webdav:<accountId>`      → Webdav
    ///   · `emby:<accountId>`        → MediaServer
    ///   · 其它（裸 provider 名）    → Cloud
    ///
    /// 用前缀而不是查表，是为了让库索引里的 provider 字段**自描述** ——
    /// 前端/后台不必先加载账号列表就能知道该调哪个 list。
    pub fn of(source_id: &str) -> Self {
        if source_id.starts_with("webdav:") {
            SourceKind::Webdav
        } else if source_id.starts_with("emby:") || source_id.starts_with("jellyfin:") {
            SourceKind::MediaServer
        } else {
            SourceKind::Cloud
        }
    }

    /// 拆出 (kind, 真实账号/厂商 id)
    pub fn split(source_id: &str) -> (Self, &str) {
        let kind = Self::of(source_id);
        let id = match kind {
            SourceKind::Webdav => source_id.strip_prefix("webdav:").unwrap_or(source_id),
            SourceKind::MediaServer => source_id
                .strip_prefix("emby:")
                .or_else(|| source_id.strip_prefix("jellyfin:"))
                .unwrap_or(source_id),
            SourceKind::Cloud => source_id,
        };
        (kind, id)
    }
}

/// 统一后的单条目录项。字段名与既有 `cloud_list` 的 item 完全一致，
/// 前端不需要为新来源写第二套渲染。
#[derive(Debug, Clone)]
pub struct SourceEntry {
    pub file_id: String,
    pub name: String,
    pub is_dir: bool,
    pub size: u64,
    /// dir | video | audio | sub | other
    pub kind: String,
    /// 媒体服务器专有：Series/Season/Episode/Folder
    pub item_type: String,
    /// 媒体服务器专有：S01E02
    pub episode_label: String,
    /// [lc-2588] 修改时间（毫秒 UTC）。0 = 上游没给。
    ///
    /// 为什么要它：文件管理器形态的列表右侧要显示「大小 / 日期」两列
    /// （boxplayer 就是这样），而各家的上游字段名与单位各不相同：
    ///   · 115      `t` 秒
    ///   · 夸克      `updated_at` 毫秒
    ///   · 百度      `server_mtime` 秒
    ///   · 阿里      `updated_at` ISO8601 字符串
    ///   · 123       `updateAt` ISO8601 字符串
    ///   · WebDAV    `getlastmodified` HTTP 日期
    /// 统一成毫秒后前端只做一次格式化，不再为每个源写一套。
    pub mtime_ms: u64,
    /// [lc-2594] 创建时间（毫秒）。0 = 上游没给。
    pub ctime_ms: u64,
    /// [lc-2594] 文件夹内的项数（夸克 `include_items`）。0 = 未知。
    pub item_count: u64,
    /// [lc-2594] 时长（秒，视频/音频）。0 = 未知。
    pub duration_sec: u64,
    /// [lc-2594] 扩展名（已小写，不含点）。空 = 无扩展名。
    pub ext: String,
}

impl SourceEntry {
    pub fn to_json(&self) -> Value {
        let mut row = json!({
            "fileId": self.file_id,
            "name": self.name,
            "isDir": self.is_dir,
            "size": self.size,
            "kind": self.kind,
        });
        if !self.item_type.is_empty() {
            row["itemType"] = json!(self.item_type);
        }
        if !self.episode_label.is_empty() {
            row["episodeLabel"] = json!(self.episode_label);
        }
        if self.mtime_ms > 0 {
            row["mtimeMs"] = json!(self.mtime_ms);
        }
        // [lc-2594] 能显示多少显示多少 —— 只输出上游真给了的字段
        if self.ctime_ms > 0 {
            row["ctimeMs"] = json!(self.ctime_ms);
        }
        if self.item_count > 0 {
            row["itemCount"] = json!(self.item_count);
        }
        if self.duration_sec > 0 {
            row["durationSec"] = json!(self.duration_sec);
        }
        if !self.ext.is_empty() {
            row["ext"] = json!(self.ext);
        }
        row
    }

    /// 从各家原生响应归一。缺字段一律降级为空串/0 —— 不猜、不造数据。
    pub fn from_json(v: &Value) -> Option<Self> {
        let file_id = v
            .get("fileId")
            .or_else(|| v.get("file_id"))
            .or_else(|| v.get("navId"))
            .and_then(|x| x.as_str())
            .unwrap_or("")
            .to_string();
        let name = v.get("name").and_then(|x| x.as_str()).unwrap_or("").to_string();
        if file_id.is_empty() || name.is_empty() {
            return None;
        }
        Some(SourceEntry {
            file_id,
            name,
            is_dir: v.get("isDir").and_then(|x| x.as_bool()).unwrap_or(false),
            size: v.get("size").and_then(|x| x.as_u64()).unwrap_or(0),
            kind: v
                .get("kind")
                .and_then(|x| x.as_str())
                .unwrap_or("other")
                .to_string(),
            item_type: v.get("itemType").and_then(|x| x.as_str()).unwrap_or("").to_string(),
            episode_label: v
                .get("episodeLabel")
                .and_then(|x| x.as_str())
                .unwrap_or("")
                .to_string(),
            // 各家适配器已把时间统一成 `mtimeMs`；这里只做数字兜底
            mtime_ms: v
                .get("mtimeMs")
                .or_else(|| v.get("mtime_ms"))
                .and_then(|x| x.as_u64())
                .unwrap_or(0),
            ctime_ms: v
                .get("ctimeMs")
                .or_else(|| v.get("ctime_ms"))
                .and_then(|x| x.as_u64())
                .unwrap_or(0),
            item_count: v
                .get("itemCount")
                .or_else(|| v.get("item_count"))
                .and_then(|x| x.as_u64())
                .unwrap_or(0),
            duration_sec: v
                .get("durationSec")
                .or_else(|| v.get("duration_sec"))
                .and_then(|x| x.as_u64())
                .unwrap_or(0),
            ext: v.get("ext").and_then(|x| x.as_str()).unwrap_or("").to_string(),
        })
    }
}

/// 一页列表结果。
pub struct SourcePage {
    pub entries: Vec<SourceEntry>,
    pub next_cursor: String,
}

/// 统一列目录。`source_id` 见 `SourceKind::of`；`parent` 是目录（网盘=fid，WebDAV=路径，Emby=itemId）。
///
/// 这是扫描器唯一需要的入口 —— 加一家新来源只要在这里补一个分支，
/// 扫描/入库/刮削/详情全部自动可用（boxplayer 的 `SourceDriver.list` 就是这个作用）。
pub async fn list_source(
    app: &AppHandle,
    source_id: &str,
    parent: &str,
    cursor: &str,
) -> Result<SourcePage, String> {
    let (kind, real_id) = SourceKind::split(source_id);
    match kind {
        SourceKind::Cloud => {
            let v = crate::cloud::cloud_list(
                app.clone(),
                real_id.to_string(),
                Some(parent.to_string()),
                Some(cursor.to_string()),
            )
            .await?;
            page_from_native(&v)
        }
        SourceKind::Webdav => {
            // WebDAV 的 PROPFIND 一次返回整层（不带游标），cursor 无意义
            let v = crate::webdav::webdav_list(real_id.to_string(), Some(parent.to_string())).await?;
            page_from_native(&v)
        }
        SourceKind::MediaServer => {
            // Emby 同样一次返回整层；item_type 用于剧→季→集的分支，
            // 这里在扫描语境下留空（扫描只关心「能否继续下钻」）
            let v = crate::emby::media_server_list(
                real_id.to_string(),
                Some(parent.to_string()),
                None,
            )
            .await?;
            page_from_native(&v)
        }
    }
}

fn page_from_native(v: &Value) -> Result<SourcePage, String> {
    let arr = v.get("items").and_then(|x| x.as_array()).cloned().unwrap_or_default();
    let entries: Vec<SourceEntry> = arr.iter().filter_map(SourceEntry::from_json).collect();
    Ok(SourcePage {
        entries,
        next_cursor: v
            .get("nextCursor")
            .and_then(|x| x.as_str())
            .unwrap_or("")
            .to_string(),
    })
}

/// [lc-2588] 文件管理器式浏览的统一入口。
///
/// 与 `list_source` 的区别：它给「扫描器」用（只关心能不能继续下钻），
/// 这个给「界面的文件列表」用 —— 要带上 `mtimeMs` 等展示字段，并且
/// **不吞掉空目录/空结果里的 total 信息**，让工具栏能显示「共 N 项」。
///
/// 前端只需调这一个命令，网盘 / WebDAV / 媒体服务器三种来源同一形状。
#[tauri::command]
pub async fn cloud_browse(
    app: tauri::AppHandle,
    source_id: String,
    parent: Option<String>,
    cursor: Option<String>,
) -> Result<Value, String> {
    let parent = parent.unwrap_or_default();
    let cursor = cursor.unwrap_or_default();
    let page = list_source(&app, &source_id, &parent, &cursor).await?;
    let items: Vec<Value> = page.entries.iter().map(|e| e.to_json()).collect();
    Ok(json!({
        "items": items,
        "nextCursor": page.next_cursor,
        "count": items.len(),
    }))
}

/// 某来源是否可被「加入媒体库」（扫描器可用性判定）。///
/// 网盘永远可扫；WebDAV 需要有账号；媒体服务器**不参与本地扫描**
/// （它的元数据由服务端提供，扫进来反而会重复且失真）—— 与既有
/// `emby.rs` 注释「媒体服务器没有 cloud_library 索引」的约定一致。
pub fn scannable(source_id: &str) -> bool {
    !matches!(SourceKind::of(source_id), SourceKind::MediaServer)
}

/// 给库索引用的来源展示名（前端不必再拼字符串）。
#[allow(dead_code)]
pub fn source_label(source_id: &str) -> String {
    let (kind, real) = SourceKind::split(source_id);
    match kind {
        SourceKind::Cloud => real.to_string(),
        SourceKind::Webdav => format!("WebDAV/{real}"),
        SourceKind::MediaServer => format!("媒体服务器/{real}"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn kind_by_prefix() {
        assert_eq!(SourceKind::of("115"), SourceKind::Cloud);
        assert_eq!(SourceKind::of("quark"), SourceKind::Cloud);
        assert_eq!(SourceKind::of("webdav:abc123"), SourceKind::Webdav);
        assert_eq!(SourceKind::of("emby:xyz"), SourceKind::MediaServer);
        assert_eq!(SourceKind::of("jellyfin:xyz"), SourceKind::MediaServer);
    }

    #[test]
    fn split_strips_prefix() {
        assert_eq!(SourceKind::split("webdav:abc"), (SourceKind::Webdav, "abc"));
        assert_eq!(SourceKind::split("emby:xyz"), (SourceKind::MediaServer, "xyz"));
        assert_eq!(SourceKind::split("jellyfin:q"), (SourceKind::MediaServer, "q"));
        assert_eq!(SourceKind::split("115"), (SourceKind::Cloud, "115"));
    }

    #[test]
    fn entry_from_cloud_shape() {
        // 网盘（cloud_list）的形状
        let v = json!({"fileId":"f1","name":"a.mkv","isDir":false,"size":100,"kind":"video"});
        let e = SourceEntry::from_json(&v).unwrap();
        assert_eq!(e.file_id, "f1");
        assert!(!e.is_dir);
        assert_eq!(e.size, 100);
        assert_eq!(e.kind, "video");
    }

    #[test]
    fn entry_from_webdav_shape() {
        // WebDAV（webdav_list）用 navId/file_id 之一
        let v = json!({"file_id":"/a/b.mkv","name":"b.mkv","isDir":false,"size":5,"kind":"video"});
        let e = SourceEntry::from_json(&v).unwrap();
        assert_eq!(e.file_id, "/a/b.mkv");
    }

    #[test]
    fn entry_from_emby_shape() {
        // Emby 带 itemType / episodeLabel
        let v = json!({"fileId":"e1","navId":"e1","name":"第 1 集","isDir":false,"size":0,"kind":"video","itemType":"Episode","episodeLabel":"S01E02"});
        let e = SourceEntry::from_json(&v).unwrap();
        assert_eq!(e.item_type, "Episode");
        assert_eq!(e.episode_label, "S01E02");
    }

    #[test]
    fn entry_rejects_incomplete() {
        assert!(SourceEntry::from_json(&json!({"name":"x"})).is_none(), "缺 fileId 不该造条目");
        assert!(SourceEntry::from_json(&json!({"fileId":"x"})).is_none(), "缺 name 不该造条目");
        assert!(SourceEntry::from_json(&json!({"fileId":"","name":""})).is_none());
    }

    #[test]
    fn to_json_roundtrip() {
        let v = json!({"fileId":"f","name":"n","isDir":true,"size":3,"kind":"dir"});
        let e = SourceEntry::from_json(&v).unwrap();
        let back = e.to_json();
        assert_eq!(back["fileId"], "f");
        assert_eq!(back["isDir"], true);
        // 空的 itemType/episodeLabel 不该出现在输出里（前端判空即可）
        assert!(back.get("itemType").is_none());
    }

    #[test]
    fn mtime_reads_millis_field_as_is() {
        // 各适配器已经把上游时间归一成毫秒写进 mtimeMs，这里只做数字读取，不做二次换算
        let ms = json!({"fileId":"a","name":"n","mtimeMs":1704067200000u64});
        assert_eq!(SourceEntry::from_json(&ms).unwrap().mtime_ms, 1_704_067_200_000);

        // 缺时间不报错，降级为 0（上游没给就是没给）
        let none = json!({"fileId":"a","name":"n"});
        assert_eq!(SourceEntry::from_json(&none).unwrap().mtime_ms, 0);
    }

    #[test]
    fn to_json_includes_mtime_only_when_known() {
        let e = SourceEntry {
            file_id: "f".into(),
            name: "n".into(),
            is_dir: false,
            size: 1,
            kind: "video".into(),
            item_type: String::new(),
            episode_label: String::new(),
            mtime_ms: 1704067200000,
            ctime_ms: 0,
            item_count: 0,
            duration_sec: 0,
            ext: String::new(),
        };
        assert_eq!(e.to_json()["mtimeMs"], 1704067200000u64);

        let unknown = SourceEntry { mtime_ms: 0, ..e };
        assert!(unknown.to_json().get("mtimeMs").is_none(), "0 不该出现在输出里");
    }

    /// [lc-2594] 能显示多少显示多少：上游真给了的字段必须出现在输出里，
    /// 没给的字段不能凭空出现（不造数据）。
    #[test]
    fn to_json_emits_detail_fields_only_when_present() {
        let base = SourceEntry {
            file_id: "f".into(),
            name: "n".into(),
            is_dir: false,
            size: 100,
            kind: "video".into(),
            item_type: String::new(),
            episode_label: String::new(),
            mtime_ms: 0,
            ctime_ms: 0,
            item_count: 0,
            duration_sec: 0,
            ext: String::new(),
        };
        let bare = base.clone().to_json();
        for k in ["mtimeMs", "ctimeMs", "itemCount", "durationSec", "ext"] {
            assert!(bare.get(k).is_none(), "缺字段时 {k} 不该出现");
        }

        let full = SourceEntry {
            mtime_ms: 1_700_000_000_000,
            ctime_ms: 1_600_000_000_000,
            item_count: 3,
            duration_sec: 1455,
            ext: "mkv".into(),
            is_dir: true,
            ..base
        }
        .to_json();
        assert_eq!(full["mtimeMs"], 1_700_000_000_000u64);
        assert_eq!(full["ctimeMs"], 1_600_000_000_000u64);
        assert_eq!(full["itemCount"], 3);
        assert_eq!(full["durationSec"], 1455);
        assert_eq!(full["ext"], "mkv");
    }

    #[test]
    fn media_server_not_scannable() {
        assert!(scannable("115"));
        assert!(scannable("webdav:a"));
        assert!(!scannable("emby:a"));
        assert!(!scannable("jellyfin:a"));
    }

    #[test]
    fn labels() {
        assert_eq!(source_label("115"), "115");
        assert_eq!(source_label("webdav:a"), "WebDAV/a");
    }
}
