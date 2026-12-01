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

/// 某来源是否可被「加入媒体库」（扫描器可用性判定）。
///
/// 网盘永远可扫；WebDAV 需要有账号；媒体服务器**不参与本地扫描**
/// （它的元数据由服务端提供，扫进来反而会重复且失真）—— 与既有
/// `emby.rs` 注释「媒体服务器没有 cloud_library 索引」的约定一致。
pub fn scannable(source_id: &str) -> bool {
    !matches!(SourceKind::of(source_id), SourceKind::MediaServer)
}

/// 给库索引用的来源展示名（前端不必再拼字符串）。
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
