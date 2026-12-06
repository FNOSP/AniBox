//! 更新安装包本地缓存与自动清理模块。
//!
//! 职责单一：只管理 `<app_data_dir>/updates` 目录中的安装包元数据与过期文件清理，
//! 与网络请求 / HTTP 续传解耦，所有核心逻辑均可在临时目录中做离线单元测试。
//!
//! 生命周期约定：
//!   1. `reconcile_on_startup(dir, current)`：应用启动时自动清掉已安装完成（<= current）
//!      或孤立残留的旧安装包；若存在尚未安装的更高版本完整包，仅保留该包与 `ready.json`。
//!   2. `reconcile_for_latest(dir, current, latest)`：每次检查更新后对账：
//!      - 当前已是最新（无更新）：清空旧安装包与残留 `.part`；
//!      - 存在新版 `latest`：若本地已有同版本且校验通过的完整包，则直接复用并清杂项；
//!        若本地是上一版未安装的旧包（如 4.6.0 < 4.7.0），立即删除旧包与 `ready.json`。
//!   3. `cleanup_before_download(dir, keep_file, keep_part)`：开始下载新版前删除其它版本
//!      的旧安装包与旧 `.part`，仅保留目标文件及其断点文件。
//!   4. `mark_installer_ready(dir, version, file, size)`：下载原子收尾后写入 `ready.json`
//!      并清理目录内除 `ready.json` 与本次安装包外的全部冗余文件。

use serde::{Deserialize, Serialize};
use std::cmp::Ordering;
use std::path::{Path, PathBuf};

use crate::update::{compare_versions, normalize_display_version, sanitize_file_name, DownloadResult};

/// 记录当前已完整校验就绪的安装包元数据。
pub const READY_META_FILE: &str = "ready.json";

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct ReadyInstallerMeta {
    pub version: String,
    pub file: String,
    pub size: u64,
}

fn meta_path(dir: &Path) -> PathBuf {
    dir.join(READY_META_FILE)
}

/// 读取并校验 `ready.json` 与对应安装包文件是否完整可用。
pub async fn read_valid_ready_meta(dir: &Path) -> Option<(ReadyInstallerMeta, PathBuf)> {
    let raw = tokio::fs::read(meta_path(dir)).await.ok()?;
    let meta: ReadyInstallerMeta = serde_json::from_slice(&raw).ok()?;
    let ver = normalize_display_version(&meta.version);
    if ver.is_empty() || meta.size == 0 {
        return None;
    }
    let file = sanitize_file_name(&meta.file).ok()?;
    let path = dir.join(&file);
    let md = tokio::fs::metadata(&path).await.ok()?;
    if !md.is_file() || md.len() != meta.size {
        return None;
    }
    Some((
        ReadyInstallerMeta {
            version: ver,
            file,
            size: meta.size,
        },
        path,
    ))
}

/// 若本地已缓存目标 `expected_version` 的完整安装包，直接返回 `DownloadResult`。
/// `expected_size > 0` 时额外校验字节数必须与远端一致，避免同名残包误用。
pub async fn inspect_ready_installer(
    dir: &Path,
    expected_version: &str,
    expected_size: u64,
) -> Option<DownloadResult> {
    let target = normalize_display_version(expected_version);
    if target.is_empty() {
        return None;
    }
    let (meta, path) = read_valid_ready_meta(dir).await?;
    if compare_versions(&meta.version, &target) != Ordering::Equal {
        return None;
    }
    if expected_size > 0 && meta.size != expected_size {
        return None;
    }
    Some(DownloadResult {
        path: path.to_string_lossy().to_string(),
        size: meta.size,
    })
}

/// 删除 `dir` 下不在 `keep_names` 中的全部普通文件（忽略子目录，不跨目录递归）。
/// 返回实际删除的文件数量。
pub async fn prune_updates_dir(dir: &Path, keep_names: &[&str]) -> usize {
    let Ok(mut rd) = tokio::fs::read_dir(dir).await else {
        return 0;
    };
    let mut removed = 0usize;
    while let Ok(Some(entry)) = rd.next_entry().await {
        let path = entry.path();
        let Ok(ft) = entry.file_type().await else {
            continue;
        };
        if !ft.is_file() {
            continue;
        }
        let name = entry.file_name();
        let name_str = name.to_string_lossy();
        let keep = keep_names.iter().any(|k| k.eq_ignore_ascii_case(&name_str));
        if !keep && tokio::fs::remove_file(&path).await.is_ok() {
            removed += 1;
        }
    }
    removed
}

/// 启动自检清理：
/// - 若存在有效的未安装更高版本包（`meta.version > current`），仅保留该包与 `ready.json`，清掉其它旧包；
/// - 否则（用户已完成升级 / 缓存损坏 / 仅有历史孤立旧包），清空 `updates/` 全部文件。
pub async fn reconcile_on_startup(dir: &Path, current_version: &str) -> usize {
    if !dir.is_dir() {
        return 0;
    }
    let cur = normalize_display_version(current_version);
    if let Some((meta, _)) = read_valid_ready_meta(dir).await {
        if !cur.is_empty() && compare_versions(&meta.version, &cur) == Ordering::Greater {
            return prune_updates_dir(dir, &[READY_META_FILE, &meta.file]).await;
        }
    }
    prune_updates_dir(dir, &[]).await
}

/// 更新检查后的缓存对账：
/// - 若无更新（`latest_version` 为空或 `<= current_version`）：清理全部旧安装包与断点；
/// - 若有更新且本地已缓存同一 `latest_version`：清理杂项并返回 `Some(DownloadResult)`；
/// - 若有更新但本地是上一版旧包（如 4.6.0 已下未装，现出 4.7.0）：**立即删除旧包与旧元数据**并返回 `None`。
pub async fn reconcile_for_latest(
    dir: &Path,
    current_version: &str,
    latest_version: Option<&str>,
) -> (Option<DownloadResult>, usize) {
    if !dir.is_dir() {
        return (None, 0);
    }
    let cur = normalize_display_version(current_version);
    let target = latest_version
        .map(normalize_display_version)
        .unwrap_or_default();

    if target.is_empty() || (!cur.is_empty() && compare_versions(&target, &cur) != Ordering::Greater)
    {
        let removed = prune_updates_dir(dir, &[]).await;
        return (None, removed);
    }

    if let Some((meta, path)) = read_valid_ready_meta(dir).await {
        if compare_versions(&meta.version, &target) == Ordering::Equal {
            let removed = prune_updates_dir(dir, &[READY_META_FILE, &meta.file]).await;
            return (
                Some(DownloadResult {
                    path: path.to_string_lossy().to_string(),
                    size: meta.size,
                }),
                removed,
            );
        }
    }

    // 下一版已发布（或本地无有效目标包）：若目录里已有旧版本安装包或旧元数据，立即删除
    // 注意：若此刻存在属于 target 版本的 `.part`（可能正在后台下载中），不要误删它。
    let target_part_hint = format!("_{}_", target.replace(['/', '\\', ' '], "_"));
    let Ok(mut rd) = tokio::fs::read_dir(dir).await else {
        return (None, 0);
    };
    let mut removed = 0usize;
    while let Ok(Some(entry)) = rd.next_entry().await {
        let Ok(ft) = entry.file_type().await else {
            continue;
        };
        if !ft.is_file() {
            continue;
        }
        let name = entry.file_name();
        let name_str = name.to_string_lossy();
        let is_target_part =
            name_str.ends_with(".part") && name_str.to_ascii_lowercase().contains(&target_part_hint.to_ascii_lowercase());
        if !is_target_part && tokio::fs::remove_file(entry.path()).await.is_ok() {
            removed += 1;
        }
    }
    (None, removed)
}

/// 开始下载新版前清理旧安装包与旧版本断点，仅保留本次目标文件名与目标 `.part`。
pub async fn cleanup_before_download(dir: &Path, target_file: &str, target_part: &str) -> usize {
    if !dir.is_dir() {
        return 0;
    }
    prune_updates_dir(dir, &[target_file, target_part]).await
}

/// 下载校验完成并 rename 为正式文件后，原子写入 `ready.json` 并清理其余冗余文件。
pub async fn mark_installer_ready(
    dir: &Path,
    version: &str,
    file: &str,
    size: u64,
) -> Result<usize, String> {
    let ver = normalize_display_version(version);
    let safe_file = sanitize_file_name(file)?;
    let meta = ReadyInstallerMeta {
        version: ver,
        file: safe_file.clone(),
        size,
    };
    let bytes = serde_json::to_vec_pretty(&meta).map_err(|e| format!("序列化安装包元数据失败: {e}"))?;
    let tmp = dir.join(format!("{READY_META_FILE}.tmp"));
    let dst = meta_path(dir);
    tokio::fs::write(&tmp, bytes)
        .await
        .map_err(|e| format!("写入安装包元数据失败: {e}"))?;
    let _ = tokio::fs::remove_file(&dst).await;
    tokio::fs::rename(&tmp, &dst)
        .await
        .map_err(|e| format!("更新安装包元数据失败: {e}"))?;
    let removed = prune_updates_dir(dir, &[READY_META_FILE, &safe_file]).await;
    Ok(removed)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::{SystemTime, UNIX_EPOCH};

    fn temp_dir(tag: &str) -> PathBuf {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let p = std::env::temp_dir().join(format!("anibox_upd_cache_{tag}_{nanos}"));
        std::fs::create_dir_all(&p).unwrap();
        p
    }

    #[tokio::test]
    async fn startup_reconcile_cleans_installed_and_keeps_newer() {
        let dir = temp_dir("startup");
        let pkg = dir.join("AniBox_4.6.0_win_x64.exe");
        let old = dir.join("AniBox_4.5.0_win_x64.exe");
        let orphan_part = dir.join("AniBox_4.4.0_win_x64.exe.part");
        tokio::fs::write(&pkg, vec![1u8; 1024]).await.unwrap();
        tokio::fs::write(&old, vec![2u8; 512]).await.unwrap();
        tokio::fs::write(&orphan_part, vec![3u8; 256]).await.unwrap();
        mark_installer_ready(&dir, "4.6.0", "AniBox_4.6.0_win_x64.exe", 1024)
            .await
            .unwrap();

        // mark_installer_ready 已自动清掉了 old 和 orphan_part
        assert!(pkg.is_file());
        assert!(!old.exists());
        assert!(!orphan_part.exists());

        // 模拟额外残留文件：当前仍是 4.5.0 时启动，应保留 4.6.0 并清除杂项
        let junk = dir.join("legacy_setup.exe");
        tokio::fs::write(&junk, vec![9u8; 100]).await.unwrap();
        let removed = reconcile_on_startup(&dir, "4.5.0").await;
        assert_eq!(removed, 1);
        assert!(pkg.is_file());
        assert!(meta_path(&dir).is_file());

        // 用户已升级到 4.6.0 后再次启动：自动清理全部旧包与元数据
        let removed2 = reconcile_on_startup(&dir, "4.6.0").await;
        assert_eq!(removed2, 2);
        assert!(!pkg.exists());
        assert!(!meta_path(&dir).exists());

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[tokio::test]
    async fn latest_reconcile_deletes_old_uninstalled_version_when_newer_arrives() {
        let dir = temp_dir("supersede");
        let v46 = dir.join("AniBox_4.6.0_win_x64.exe");
        tokio::fs::write(&v46, vec![7u8; 2048]).await.unwrap();
        mark_installer_ready(&dir, "4.6.0", "AniBox_4.6.0_win_x64.exe", 2048)
            .await
            .unwrap();

        // 最新版仍是 4.6.0 → 命中复用
        let (cached, removed_same) = reconcile_for_latest(&dir, "4.5.0", Some("4.6.0")).await;
        assert_eq!(removed_same, 0);
        assert_eq!(cached.as_ref().map(|d| d.size), Some(2048));
        assert!(v46.is_file());

        // 新一版 4.7.0 发布（用户一直未装 4.6.0）→ 自动删除 4.6.0 安装包与元数据
        let (cached_new, removed_old) = reconcile_for_latest(&dir, "4.5.0", Some("4.7.0")).await;
        assert!(cached_new.is_none());
        assert_eq!(removed_old, 2);
        assert!(!v46.exists());
        assert!(!meta_path(&dir).exists());

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[tokio::test]
    async fn cleanup_before_download_preserves_only_target_part() {
        let dir = temp_dir("before_dl");
        let old_pkg = dir.join("AniBox_4.6.0_win_x64.exe");
        let old_part = dir.join("AniBox_4.6.0_win_x64.exe.part");
        let new_part = dir.join("AniBox_4.7.0_win_x64.exe.part");
        tokio::fs::write(&old_pkg, vec![1u8; 64]).await.unwrap();
        tokio::fs::write(&old_part, vec![2u8; 64]).await.unwrap();
        tokio::fs::write(&new_part, vec![3u8; 128]).await.unwrap();

        let removed = cleanup_before_download(
            &dir,
            "AniBox_4.7.0_win_x64.exe",
            "AniBox_4.7.0_win_x64.exe.part",
        )
        .await;
        assert_eq!(removed, 2);
        assert!(!old_pkg.exists());
        assert!(!old_part.exists());
        assert!(new_part.is_file());

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[tokio::test]
    async fn inspect_ready_installer_rejects_size_mismatch_or_wrong_version() {
        let dir = temp_dir("inspect");
        let v46 = dir.join("AniBox_4.6.0_win_x64.exe");
        tokio::fs::write(&v46, vec![5u8; 512]).await.unwrap();
        mark_installer_ready(&dir, "4.6.0", "AniBox_4.6.0_win_x64.exe", 512)
            .await
            .unwrap();

        assert!(inspect_ready_installer(&dir, "v4.6.0", 512).await.is_some());
        assert!(inspect_ready_installer(&dir, "4.6.0", 0).await.is_some());
        assert!(inspect_ready_installer(&dir, "4.6.0", 999).await.is_none());
        assert!(inspect_ready_installer(&dir, "4.7.0", 512).await.is_none());

        let _ = std::fs::remove_dir_all(&dir);
    }
}
