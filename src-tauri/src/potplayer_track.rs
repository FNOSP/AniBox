//! PotPlayer 整季连播切集追踪器（窗口标题 + 本地 HTTP Relay 活跃流双通道）。
//!
//! 背景：PotPlayer 没有 mpv 式的富 JSON IPC，原 `spawn_potplayer_watcher` 只能通过
//! `potctl.exe info` 读到 `(position, duration, state)`，无法感知用户在 PotPlayer 内
//! 手动切下一集 / 上一集 / 播放列表选集 / 自动连播。结果前端 `usePlaybackProgress` 与
//! Rust `fnos_progress` 始终停留在首播那一集的 `item_guid` 上，主页「继续观看」进度不更新。
//!
//! 方案（三级信号 + 切集防串集护栏）：
//!   1. **窗口标题识别（优先级最高）**：Windows `FindWindowW` + `GetWindowTextW` 读 PotPlayer
//!      主窗口标题，按最长边界匹配当前会话登记表里的 `display_stem`（避免 `S1E1` 误撞 `S1E10`），
//!      同时兼容百分号编码标题；不受 PotPlayer 播放列表预读/时长扫描干扰。
//!   2. **本地 HTTP Relay 活跃流追踪（兜底）**：即使用户关闭「标题栏显示文件名」或视频容器
//!      内嵌通用 Title 标签导致标题无法区分，每集在本地 relay 都有独立 `relay_id`；只有主视频
//!      `GET` 请求真正跨过视频流传输阈值（默认 256 KiB）或整文件读完后，才提升为活跃流，
//!      规避 `HEAD` / 文件头探测误触发，且每条连接只触发一次，防止旧连接尾包覆盖新集。
//!   3. **切集防串集护栏（`SwitchGuard`）**：切集瞬间的 1~3 秒过渡期内，若 `potctl info` 仍返回
//!      上一集残留的高位进度（如片尾或暂停前位置），丢弃该残留读数，避免把上一集进度写进新集。

use std::sync::{Mutex, OnceLock};

/// Relay 普通视频流触发「确认正在播放该集」的最小单连接写出字节数（256 KiB）。
/// 远大于常见元数据/头信息探针（通常 16~64 KiB），又远小于任何正常视频开播首秒缓冲（1~5 MiB）。
pub const RELAY_ACTIVE_MIN_BYTES: u64 = 256 * 1024;

/// 登记在当前 PotPlayer 会话里的单集元信息。
#[derive(Clone, Debug, PartialEq)]
pub struct PotEpisode {
    /// 本地 HTTP relay 分配的唯一 ID（`/relay/<id>/...`）
    pub relay_id: String,
    /// 上游原始播放 URL（飞牛库内为 `http://127.0.0.1:22346/api/v1/playvideo/<guid>?...`）
    pub upstream_url: String,
    /// 条目真实单集 guid（飞牛 `play/record` 所需；非飞牛源可为空）
    pub item_guid: String,
    /// 经 `player::sanitize_display_name` 处理后的可读文件名主干（无扩展名）
    pub display_stem: String,
    /// 集号标签（如 `"S1E2"`；用于同步更新本地 `history.json`）
    pub episode_label: String,
    /// 预估总时长（秒；0 表示未知）
    pub duration_secs: f64,
}

/// 切集判定来源（用于诊断日志）。
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum DetectSource {
    WindowTitle,
    RelayStream,
}

impl DetectSource {
    pub fn as_str(self) -> &'static str {
        match self {
            DetectSource::WindowTitle => "window-title",
            DetectSource::RelayStream => "relay-stream",
        }
    }
}

/// 切集识别结果。
#[derive(Clone, Debug, PartialEq)]
pub struct DetectedEpisode {
    pub episode: PotEpisode,
    pub source: DetectSource,
}

#[derive(Clone, Debug, Default)]
struct PotSession {
    generation: u64,
    /// 本地 `history.json` 记录定位键（`history-recorded` 给出的 `guid`）
    session_guid: String,
    /// 播放来源（`"fnos"` | `"webrs"`）
    session_source: String,
    /// 本次会话登记的全部集（首播点击集 + `/Current /add` 追加的其余集）
    episodes: Vec<PotEpisode>,
    /// 最近一次在本地 HTTP relay 确认进入真实视频流传输的 `relay_id`
    relay_active_id: Option<String>,
}

fn state() -> &'static Mutex<Option<PotSession>> {
    static STATE: OnceLock<Mutex<Option<PotSession>>> = OnceLock::new();
    STATE.get_or_init(|| Mutex::new(None))
}

/// 启动新的 PotPlayer 会话，登记首播点击集。
pub fn begin_session(
    generation: u64,
    session_guid: &str,
    session_source: &str,
    initial: PotEpisode,
) {
    let initial_id = initial.relay_id.clone();
    if let Ok(mut guard) = state().lock() {
        *guard = Some(PotSession {
            generation,
            session_guid: session_guid.to_string(),
            session_source: session_source.to_string(),
            episodes: vec![initial],
            relay_active_id: if initial_id.is_empty() {
                None
            } else {
                Some(initial_id)
            },
        });
    }
}

/// 补齐首播点击集的集号标签与预估时长（`play_item` 拿到完整 `PlaylistEntry` 后调用）。
pub fn update_initial_episode_meta(
    generation: u64,
    item_guid: &str,
    episode_label: &str,
    duration_secs: f64,
) {
    let Ok(mut guard) = state().lock() else { return };
    let Some(sess) = guard.as_mut() else { return };
    if sess.generation != generation {
        return;
    }
    if let Some(ep) = sess
        .episodes
        .iter_mut()
        .find(|e| (!item_guid.is_empty() && e.item_guid == item_guid) || e.episode_label.is_empty())
    {
        if !episode_label.is_empty() {
            ep.episode_label = episode_label.to_string();
        }
        if duration_secs > 0.0 && ep.duration_secs <= 0.0 {
            ep.duration_secs = duration_secs;
        }
    }
}

/// 向当前 PotPlayer 会话追加一集（供 `/Current /add` 整季面板同步登记）。
pub fn register_episode(generation: u64, ep: PotEpisode) {
    let Ok(mut guard) = state().lock() else { return };
    let Some(sess) = guard.as_mut() else { return };
    if sess.generation != generation {
        return;
    }
    if sess.episodes.iter().any(|e| e.relay_id == ep.relay_id) {
        return;
    }
    sess.episodes.push(ep);
}

/// 标记某个 `relay_id` 已在本地 HTTP relay 进入真实视频流传输。
/// 只有属于当前会话的 `relay_id` 才会生效，旧会话的残留连接自动忽略。
pub fn note_relay_stream_active(relay_id: &str) {
    if relay_id.is_empty() {
        return;
    }
    let Ok(mut guard) = state().lock() else { return };
    let Some(sess) = guard.as_mut() else { return };
    if sess.episodes.iter().any(|e| e.relay_id == relay_id) {
        sess.relay_active_id = Some(relay_id.to_string());
    }
}

/// 读取当前会话的 `(session_guid, session_source)` 与首播集快照。
pub fn session_snapshot(generation: u64) -> Option<(String, String, Option<PotEpisode>)> {
    let guard = state().lock().ok()?;
    let sess = guard.as_ref()?;
    if sess.generation != generation {
        return None;
    }
    Some((
        sess.session_guid.clone(),
        sess.session_source.clone(),
        sess.episodes.first().cloned(),
    ))
}

/// 清理指定代次的会话（仅当代次匹配时清空，防止旧 watcher 误清新会话）。
pub fn clear_session(generation: u64) {
    if let Ok(mut guard) = state().lock() {
        if guard.as_ref().is_some_and(|s| s.generation == generation) {
            *guard = None;
        }
    }
}

/// 强制清空当前会话（`stop_potplayer` 使用）。
pub fn clear_all() {
    if let Ok(mut guard) = state().lock() {
        *guard = None;
    }
}

/// 解析当前 PotPlayer 正在播放的剧集：
///   1. 优先用窗口标题（`window_title`）在当前会话登记表里做严格边界最长匹配；
///   2. 标题未命中时，回落到当前会话最近确认进入流式传输的 `relay_active_id`。
pub fn resolve_active_episode(
    generation: u64,
    window_title: Option<&str>,
) -> Option<DetectedEpisode> {
    let guard = state().lock().ok()?;
    let sess = guard.as_ref()?;
    if sess.generation != generation || sess.episodes.is_empty() {
        return None;
    }
    resolve_from_parts(
        &sess.episodes,
        window_title,
        sess.relay_active_id.as_deref(),
    )
}

/// 纯逻辑核心决策函数（便于单元测试覆盖所有边界条件）。
pub(crate) fn resolve_from_parts(
    episodes: &[PotEpisode],
    window_title: Option<&str>,
    relay_active_id: Option<&str>,
) -> Option<DetectedEpisode> {
    if episodes.is_empty() {
        return None;
    }
    if let Some(title) = window_title.map(str::trim).filter(|s| !s.is_empty()) {
        if let Some(ep) = match_episode_by_window_title(episodes, title) {
            return Some(DetectedEpisode {
                episode: ep.clone(),
                source: DetectSource::WindowTitle,
            });
        }
    }
    if let Some(rid) = relay_active_id.filter(|s| !s.is_empty()) {
        if let Some(ep) = episodes.iter().find(|e| e.relay_id == rid) {
            return Some(DetectedEpisode {
                episode: ep.clone(),
                source: DetectSource::RelayStream,
            });
        }
    }
    None
}

/// 检查 `haystack` 中是否以合法文件名边界包含 `needle`：
/// 防止短前缀（如 `剧名 - S1E1`）误匹配到更长集号（如 `剧名 - S1E10.mp4 - PotPlayer`）。
fn contains_with_boundary(haystack: &str, needle: &str) -> bool {
    if needle.is_empty() {
        return false;
    }
    let mut from = 0usize;
    while let Some(rel) = haystack[from..].find(needle) {
        let start = from + rel;
        let end = start + needle.len();
        let before_ok = haystack[..start]
            .chars()
            .next_back()
            .map(|c| !c.is_ascii_alphanumeric())
            .unwrap_or(true);
        let after_ok = haystack[end..]
            .chars()
            .next()
            .map(|c| !c.is_ascii_alphanumeric())
            .unwrap_or(true);
        if before_ok && after_ok {
            return true;
        }
        // 前进一个 UTF-8 字符继续查找，避免死循环
        let step = haystack[start..]
            .chars()
            .next()
            .map(char::len_utf8)
            .unwrap_or(1);
        from = start + step;
    }
    false
}

/// 按窗口标题匹配唯一剧集：
///   - 同时尝试原窗口标题和 URL 解码后的标题（兼容部分 PotPlayer 版本标题栏保留 `%xx` 的情形）；
///   - 优先匹配 `display_stem` 最长的条目；
///   - 若同等最长长度出现多条重名条目（有歧义），返回 `None` 交由 Relay 精确判定。
pub(crate) fn match_episode_by_window_title<'a>(
    episodes: &'a [PotEpisode],
    window_title: &str,
) -> Option<&'a PotEpisode> {
    let decoded = urlencoding::decode(window_title).ok();
    let mut best: Option<(&'a PotEpisode, usize)> = None;
    let mut ambiguous = false;

    for ep in episodes {
        let stem = ep.display_stem.trim();
        if stem.is_empty() {
            continue;
        }
        let matched = contains_with_boundary(window_title, stem)
            || decoded
                .as_deref()
                .is_some_and(|d| contains_with_boundary(d, stem));
        if !matched {
            continue;
        }
        let score = stem.len();
        match best {
            None => {
                best = Some((ep, score));
                ambiguous = false;
            }
            Some((_, best_score)) if score > best_score => {
                best = Some((ep, score));
                ambiguous = false;
            }
            Some((best_ep, best_score)) if score == best_score => {
                if best_ep.relay_id != ep.relay_id {
                    ambiguous = true;
                }
            }
            _ => {}
        }
    }

    if ambiguous {
        None
    } else {
        best.map(|(ep, _)| ep)
    }
}

/// 切集瞬间的防串集护栏。
///
/// 当检测到 PotPlayer 从上一集切到新一集时，接下来的 1~3 秒轮询里，`potctl info`
/// 可能尚未刷新而短暂回传上一集的旧 `(position, duration)`（例如上一集播到 10:00
/// 或片尾 23:58 时手动切下一集）。若直接上报，会把上一集的高进度污染进新一集，
/// 甚至把新一集直接误判成片尾看完。
#[derive(Clone, Debug)]
pub struct SwitchGuard {
    prev_pos: f64,
    prev_dur: f64,
    ticks_left: u8,
}

impl SwitchGuard {
    /// 上一集已播过一段（> 15s）才需要启用护栏；刚开播即切集无需拦截。
    pub fn arm(prev_pos: f64, prev_dur: f64) -> Option<Self> {
        if prev_pos.is_finite() && prev_pos > 15.0 {
            Some(Self {
                prev_pos,
                prev_dur: if prev_dur.is_finite() && prev_dur > 0.0 {
                    prev_dur
                } else {
                    0.0
                },
                ticks_left: 3,
            })
        } else {
            None
        }
    }

    /// 检验本拍 `(pos, dur)` 是否应作为「疑似上一集残留读数」跳过。
    /// 返回 `true` 表示跳过本拍；返回 `false` 表示已确认进入新集或过渡期结束，调用方应清除护栏。
    pub fn should_skip(&mut self, pos: f64, dur: f64) -> bool {
        if self.ticks_left == 0 {
            return false;
        }
        let pos_near_prev = pos > 15.0 && (pos - self.prev_pos).abs() <= 5.0;
        let dur_near_prev = self.prev_dur <= 0.0 || (dur - self.prev_dur).abs() <= 2.0;
        if pos_near_prev && dur_near_prev {
            self.ticks_left -= 1;
            true
        } else {
            self.ticks_left = 0;
            false
        }
    }
}

/// 读取当前运行中的 PotPlayer 主窗口标题（纯 Win32 API，零子进程开销）。
/// 窗口类名查找顺序与 `proxy/potctl/main.go` 保持一致（`PotPlayer64` → `PotPlayer`）。
#[cfg(target_os = "windows")]
pub fn query_potplayer_window_title() -> Option<String> {
    use windows_sys::Win32::UI::WindowsAndMessaging::{FindWindowW, GetWindowTextW};

    for cls in ["PotPlayer64", "PotPlayer"] {
        let wide: Vec<u16> = cls.encode_utf16().chain(std::iter::once(0)).collect();
        let hwnd = unsafe { FindWindowW(wide.as_ptr(), std::ptr::null()) };
        if hwnd.is_null() {
            continue;
        }
        let mut buf = [0u16; 512];
        let len = unsafe { GetWindowTextW(hwnd, buf.as_mut_ptr(), buf.len() as i32) };
        if len > 0 {
            let text = String::from_utf16_lossy(&buf[..len as usize]);
            let trimmed = text.trim();
            if !trimmed.is_empty() {
                return Some(trimmed.to_string());
            }
        }
    }
    None
}

#[cfg(not(target_os = "windows"))]
pub fn query_potplayer_window_title() -> Option<String> {
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    fn mk_ep(id: &str, guid: &str, stem: &str, label: &str) -> PotEpisode {
        PotEpisode {
            relay_id: id.into(),
            upstream_url: format!("http://127.0.0.1:22346/api/v1/playvideo/{guid}?token=t"),
            item_guid: guid.into(),
            display_stem: stem.into(),
            episode_label: label.into(),
            duration_secs: 1440.0,
        }
    }

    #[test]
    fn window_title_distinguishes_s1e1_from_s1e10() {
        let eps = vec![
            mk_ep("r1", "g1", "葬送的芙莉莲 - S1E1", "S1E1"),
            mk_ep("r10", "g10", "葬送的芙莉莲 - S1E10", "S1E10"),
        ];
        let hit10 = resolve_from_parts(
            &eps,
            Some("葬送的芙莉莲 - S1E10.mp4 - PotPlayer"),
            Some("r1"),
        )
        .unwrap();
        assert_eq!(hit10.episode.item_guid, "g10");
        assert_eq!(hit10.source, DetectSource::WindowTitle);

        let hit1 = resolve_from_parts(
            &eps,
            Some("葬送的芙莉莲 - S1E1.mp4 - PotPlayer"),
            Some("r10"),
        )
        .unwrap();
        assert_eq!(hit1.episode.item_guid, "g1");
        assert_eq!(hit1.source, DetectSource::WindowTitle);
    }

    #[test]
    fn window_title_supports_percent_encoded_name() {
        let eps = vec![
            mk_ep("r1", "g1", "葬送的芙莉莲 - S1E1_ 冒险的终点", "S1E1"),
            mk_ep("r2", "g2", "葬送的芙莉莲 - S1E2_ 没必要是魔法", "S1E2"),
        ];
        let encoded_title = format!(
            "{}.mp4 - PotPlayer",
            urlencoding::encode("葬送的芙莉莲 - S1E2_ 没必要是魔法")
        );
        let hit = resolve_from_parts(&eps, Some(&encoded_title), Some("r1")).unwrap();
        assert_eq!(hit.episode.item_guid, "g2");
        assert_eq!(hit.source, DetectSource::WindowTitle);
    }

    #[test]
    fn falls_back_to_relay_stream_when_title_hides_filename() {
        let eps = vec![
            mk_ep("r1", "g1", "葬送的芙莉莲 - S1E1_ 冒险的终点", "S1E1"),
            mk_ep("r2", "g2", "葬送的芙莉莲 - S1E2_ 没必要是魔法", "S1E2"),
        ];
        // 用户关闭了标题栏文件名，或容器内嵌了不含集号的通用 Title tag
        let hit = resolve_from_parts(&eps, Some("PotPlayer"), Some("r2")).unwrap();
        assert_eq!(hit.episode.item_guid, "g2");
        assert_eq!(hit.source, DetectSource::RelayStream);

        let hit_generic = resolve_from_parts(&eps, Some("葬送的芙莉莲 - PotPlayer"), Some("r2")).unwrap();
        assert_eq!(hit_generic.episode.item_guid, "g2");
        assert_eq!(hit_generic.source, DetectSource::RelayStream);
    }

    #[test]
    fn ambiguous_duplicate_stems_fall_back_to_relay() {
        let eps = vec![
            mk_ep("r1", "g1", "同名视频", ""),
            mk_ep("r2", "g2", "同名视频", ""),
        ];
        let hit = resolve_from_parts(&eps, Some("同名视频.mp4 - PotPlayer"), Some("r2")).unwrap();
        assert_eq!(hit.episode.item_guid, "g2");
        assert_eq!(hit.source, DetectSource::RelayStream);
    }

    #[test]
    fn switch_guard_filters_stale_position_and_allows_fresh_start() {
        // 上一集播到 600s（或片尾 1438s）后切集
        let mut g = SwitchGuard::arm(1438.0, 1440.0).unwrap();
        // 切集瞬间读到上一集残留片尾 1439s → 拦截！
        assert!(g.should_skip(1439.0, 1440.0));
        // 下一拍 PotPlayer 切入新集 1s → 立刻放行！
        assert!(!g.should_skip(1.0, 1450.0));
        // 放行后护栏已失效，即使新集快进到 1439s 也不再拦截
        assert!(!g.should_skip(1439.0, 1440.0));
    }

    #[test]
    fn switch_guard_expires_after_three_ticks_for_same_resume_point() {
        // 极端情形：新集恰好从与上一集完全相同的续播点 600s 暂停/续播
        let mut g = SwitchGuard::arm(600.0, 1440.0).unwrap();
        assert!(g.should_skip(600.0, 1440.0));
        assert!(g.should_skip(601.0, 1440.0));
        assert!(g.should_skip(602.0, 1440.0));
        // 第 4 拍必须放行，不能永久吞掉进度
        assert!(!g.should_skip(603.0, 1440.0));
    }

    #[test]
    fn switch_guard_not_armed_for_early_switch() {
        assert!(SwitchGuard::arm(0.0, 1440.0).is_none());
        assert!(SwitchGuard::arm(10.0, 1440.0).is_none());
    }

    #[test]
    fn session_generation_isolates_old_watchers_and_relays() {
        let g_old = 99_001;
        let g_new = 99_002;
        begin_session(g_old, "s1", "fnos", mk_ep("r1", "g1", "剧A - S1E1", "S1E1"));
        register_episode(g_old, mk_ep("r2", "g2", "剧A - S1E2", "S1E2"));
        note_relay_stream_active("r2");
        let hit = resolve_active_episode(g_old, Some("PotPlayer")).unwrap();
        assert_eq!(hit.episode.item_guid, "g2");

        // 新会话接管后，旧代次查询必须返回 None，旧会话的 relay 激活也不能污染新会话
        begin_session(g_new, "s2", "fnos", mk_ep("r9", "g9", "剧B - S1E1", "S1E1"));
        assert!(resolve_active_episode(g_old, Some("剧A - S1E2.mp4 - PotPlayer")).is_none());
        note_relay_stream_active("r2");
        let hit_new = resolve_active_episode(g_new, Some("PotPlayer")).unwrap();
        assert_eq!(hit_new.episode.item_guid, "g9");

        // 旧代次 clear_session 不能误清新会话
        clear_session(g_old);
        assert!(resolve_active_episode(g_new, Some("PotPlayer")).is_some());
        clear_session(g_new);
    }
}
