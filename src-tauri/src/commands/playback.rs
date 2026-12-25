//! 媒体播放启动、选集列表组装、跳过元数据推送、清晰度/版本热切换与 mpv 控制命令层（从 lib.rs 拆出）。

use crate::commands::auth::relogin;
use crate::commands::media::DETAIL_LIST_TTL_SECS;
#[cfg(not(feature = "store"))]
use crate::duanju;
use crate::{
    cloud_as_fn, config, danmaku_shim, disk_cache, emby_as_fn, fnapi, fnos_progress, history,
    libmpv, mpv_integrated, nas_duanju, nas_service, player, potplayer_track, proxy, zh, AppState,
};
use config::Config;
use serde_json::{json, Value};
use tauri::{AppHandle, Emitter, Manager, State};

/// [lc-1615] 播放解析结果。原先是 `(guid, type, title)` 三元组；观影记录要在「成功起播」
/// 那一刻落盘海报/锚点 id/季集号等元数据，而 play/info 的响应本就包含它们 —— 就地扩展，
/// 免得起播后再补一次网络请求。
struct PlayResolution {
    /// 拉流用 guid（Episode/Movie）
    play_guid: String,
    /// [progress] 该条目的媒体/流 guid（play/info 顶层字段）——回传飞牛 `play/record` 必需。
    media_guid: String,
    video_guid: String,
    audio_guid: String,
    subtitle_guid: String,
    /// 类型（Movie / Episode / ...）
    kind: String,
    /// 展示标题（`剧名 - SxxEyy: 集名` 形态，供 mpv force-media-title）
    media_title: String,
    /// 剧名（电影为空）
    tv_title: String,
    /// 集名（item.title；电影 = 片名）
    ep_title: String,
    /// 海报（NAS 相对路径；可能为空）
    poster: String,
    /// trim_id 锚点解析出的 TMDB / Bangumi id（可能为空）
    tmdb_id: String,
    bgm_id: String,
    /// 季号 / 集号（0 = 无）
    season: i64,
    episode: i64,
    /// 所属季 guid（剧集 = play/info 的 parent_guid；电影为空）
    parent_guid: String,
    /// [speed] 剧级 guid（跨季也同一部剧）
    series_guid: String,
    /// [lc-1631] 条目总时长（ms；0 = 未知）
    duration_ms: u64,
    /// [lc-2365] 服务端续播点（`play/info` 顶层 `ts`，秒；0 = 无进度）
    pos_secs: f64,
    /// [live] 电视直播直链（`play/info.live_channels[].path`）
    live_url: Option<String>,
}

/// [live] 从 `play/info` 响应里挑选直播线路，返回 `(path, 线路名)`。
///
/// 规则（照抄旧项目 Fntv-Plus `processSingleMedia`）：
///   1. 优先第一条 `can_play != 0`（缺省视为可播）且有非空 `path` 的线路；
///   2. 若没有可播标记，退回第一条有非空 `path` 的线路；
///   3. 完全没有 `live_channels` / 无可用 path → `None`（按普通媒体走代理）。
pub(crate) fn pick_live_channel(info: &Value) -> Option<(String, Option<String>)> {
    let arr = info.get("live_channels")?.as_array()?;
    let has_path = |c: &&Value| {
        c.get("path")
            .and_then(|p| p.as_str())
            .map(|s| !s.trim().is_empty())
            .unwrap_or(false)
    };
    let chan = arr
        .iter()
        .find(|c| {
            has_path(c)
                && c.get("can_play")
                    .and_then(|x| x.as_i64())
                    .map(|n| n != 0)
                    .unwrap_or(true)
        })
        .or_else(|| arr.iter().find(has_path))?;
    let path = chan.get("path")?.as_str()?.trim().to_string();
    if path.is_empty() {
        return None;
    }
    let name = chan
        .get("file_name")
        .and_then(|p| p.as_str())
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty());
    Some((path, name))
}

/// [lc-2365] 从 `play/info` 响应解析**服务端续播点**（秒）。
///
/// 字段层级由参考实现实测确定（`Fntv-Plus/src/modules/fn_api/types.ts`）：
///   · 进度字段是响应**顶层**的 `ts`（`PlayInfo.ts`，注释「播放进度时间戳（秒）」）；
///   · `data.item` 里同用途的字段叫 `watched_ts`（`PlayInfo.item.watched_ts`）——
///     **`item` 里没有 `ts`**。lc-1841 当年读的是 `item.ts`，所以续播点恒为 0，
///     只剩 mpv 本地 watch-later 一层；而 watch-later 的键含代理直链整条 URL
///     （token/端口/sourceIndex 都在 query 里），换机重装/换链后即失配 → 「每次从 0 开始」。
///
/// 取值顺序：顶层 `ts` → 顶层 `watched_ts` → `item.watched_ts`。
/// 兼容字符串数字（个别版本把秒数写成 `"1234"`）；负数/非法一律按 0（= 无进度）。
pub(crate) fn play_secs_from_play_info(info: &Value) -> f64 {
    fn num_at(v: Option<&Value>) -> i64 {
        let Some(v) = v else { return 0 };
        v.as_i64()
            .or_else(|| v.as_f64().map(|f| f as i64))
            .or_else(|| v.as_str().and_then(|s| s.trim().parse::<i64>().ok()))
            .unwrap_or(0)
    }
    let it = info.get("item");
    let p = num_at(info.get("ts"))
        .max(0)
        .max(num_at(info.get("watched_ts")))
        .max(num_at(it.and_then(|i| i.get("watched_ts"))));
    p as f64
}

/// [lc-105] 解析「真正要拉流的 guid」：`POST /v/api/v1/play/info {item_guid}` → 取回 `data.guid`
/// （Episode/Movie）。**mpv 路径与页面内 `<video>` 路径共用这一份**（lc-102/103 实测结论：
/// 代理只认具体媒体的 guid，给容器 guid 会 500）。会话失效时会用保存的密码静默重登一次。
async fn resolve_play_guid(
    app: &AppHandle,
    state: &AppState,
    cfg: &mut Config,
    guid: &str,
    media_guid: Option<&str>,
) -> Result<PlayResolution, String> {
    let client = fnapi::new_client();
    // [版本] 照抄 FlyNarwhal：选中某个版本时把它的 `media_guid` 一并交给 play/info，
    // 服务端返回该媒体文件对应的拉流 guid / 音频字幕流；不传则由服务端按
    // 「上次播放的版本」/ 默认版本决定（与飞鲸详情页的默认选中逻辑一致）。
    let media_guid = media_guid.map(|s| s.trim()).filter(|s| !s.is_empty());
    let body = || {
        let mut b = json!({ "item_guid": guid });
        if let Some(mg) = media_guid {
            b["media_guid"] = json!(mg);
        }
        b
    };
    let mut probe = client
        .call(&cfg.server, "/v/api/v1/play/info", "POST", &cfg.token, Some(body()))
        .await;
    if probe.is_err() && !cfg.password.is_empty() {
        libmpv::trace("[play/info] 失败，尝试用保存的密码静默重登后重试");
        match relogin(app, cfg).await {
            Ok(fresh) => {
                *state.config.write().await = fresh.clone();
                *cfg = fresh;
                probe = client
                    .call(&cfg.server, "/v/api/v1/play/info", "POST", &cfg.token, Some(body()))
                    .await;
            }
            Err(e) => libmpv::trace(&format!("[play/info] 重登失败: {e}")),
        }
    }
    match probe {
        Ok(info) => {
            let t = info.get("type").and_then(|x| x.as_str()).unwrap_or("");
            let mut g = guid.to_string();
            if let Some(x) = info.get("guid").and_then(|x| x.as_str()) {
                if !x.is_empty() {
                    g = x.to_string();
                }
            }
            // [lc-1556] 提取标题（供 mpv 的 force-media-title）：uosc_danmaku 靠
            // media-title 解析番名/集数来走「自建源 → B站 → 弹弹play」的加载链，
            // 没有标题时脚本会直接跳过自动匹配（用户看到的"变成兜底弹弹play"）。
            // 标题拼法对齐主仓库 mpv.ts getTitle()：`剧名 - S1E5: 集名`（电影只有集名）。
            let it = info.get("item").cloned().unwrap_or_else(|| json!({}));
            let get_s = |k: &str| {
                it.get(k)
                    .and_then(|v| v.as_str())
                    .map(|s| s.trim().to_string())
                    .filter(|s| !s.is_empty())
            };
            let get_n = |k: &str| {
                it.get(k)
                    .and_then(|v| v.as_i64())
                    .or_else(|| it.get(k).and_then(|v| v.as_f64()).map(|f| f as i64))
                    // 部分版本把集号/季号写成字符串（"3"），别因此退化成 0。
                    .or_else(|| {
                        it.get(k)
                            .and_then(|v| v.as_str())
                            .and_then(|s| s.trim().parse::<i64>().ok())
                    })
                    .unwrap_or(0)
            };
            // [progress] 飞牛 `play/record` 需要的流 guid（play/info 顶层，实测同旧项目）。
            let top_s = |k: &str| {
                info.get(k)
                    .and_then(|v| v.as_str())
                    .unwrap_or("")
                    .trim()
                    .to_string()
            };
            // [live] 电视直播：play/info 顶层 `live_channels[]` 才是可播地址
            // （如 `http://192.168.31.170:1905/{streamId}`，网关 302 → 外部 CDN HLS）。
            // 与旧项目 Fntv-Plus `src/main/handlers/plugins/media.ts:926-941` 一致。
            let live = pick_live_channel(&info);
            let live_url = live.as_ref().map(|(u, _)| u.clone());
            let live_name = live.as_ref().and_then(|(_, n)| n.clone());
            if let Some(u) = &live_url {
                libmpv::trace(&format!(
                    "[play/info] 直播线路: {} → {}",
                    live_name.as_deref().unwrap_or("线路"),
                    &u.chars().take(120).collect::<String>()
                ));
            }
            let ep_title = get_s("title")
                .or_else(|| get_s("name"))
                // 最后兜底：个别条目只有文件名（带扩展名，聊胜于无）。
                .or_else(|| get_s("file_name"))
                .or_else(|| {
                    let t = top_s("title");
                    (!t.is_empty()).then_some(t)
                })
                .or_else(|| {
                    let t = top_s("name");
                    (!t.is_empty()).then_some(t)
                })
                .or_else(|| live_name.clone())
                .unwrap_or_default();
            // [title] 剧名来源：`item.tv_title` 并非每集都有；飞牛 `play/info` 的条目上
            // 更常见的字段是 `item.parent_title`（旧项目 skip/douban 同步都用
            // `parent_title || title`）。只读 tv_title 会让剧集标题退化成「只剩集标题」，
            // 弹幕按番名匹配自然失败。这里按 tv_title → parent_title → 顶层同名字段逐级兜底。
            let tv_title = get_s("tv_title")
                .or_else(|| get_s("parent_title"))
                .or_else(|| {
                    let t = top_s("parent_title");
                    (!t.is_empty()).then_some(t)
                })
                .or_else(|| {
                    let t = top_s("tv_title");
                    (!t.is_empty()).then_some(t)
                });
            // 季/集号同样做 snake_case / camelCase 双格式兼容（飞牛各版本不一致）。
            let season = get_n("season_number").max(get_n("seasonNumber"));
            let episode = get_n("episode_number").max(get_n("episodeNumber"));
            // [lc-1561] 季/集号缺失时不拼 "S0E0"：那会在弹幕面板的番名里留下 "- : " 残渣
            // （fnOS 未提供 season/episode 时 season=episode=0 → "番名 - S0E0: 集名" →
            // uosc_danmaku 的 bili_fast_parse 剥掉 "S0E0" 后只剩 "番名 - : 集名"）。
            // 现在统一交给 `playlist_episode_title`：集号 > 0 才拼 SxxEyy（季号缺省记 0，
            // 特别篇也能看出集号），集名缺失时保留 SxxEyy 而不留裸冒号。
            // [lc-1615] tv_title 之后还要进历史记录，这里只借用不移动。
            let media_title = playlist_episode_title(
                tv_title.as_deref().unwrap_or(""),
                season,
                episode,
                &ep_title,
            );
            // [lc-1561] 自建源的「系列级匹配记忆」用季 guid 做键（同一部剧的各集共用，
            // 命中一次后续集免搜索）。主仓库要再发一次 play/info 才拿到（resolveSeriesKey），
            // 这里响应就在手上，直取省一次往返。字段名与主仓库同口径：
            // parent_guid 优先，其次 item.parent_guid；都没有则退回本集 guid。
            let parent_guid = info
                .get("parent_guid")
                .and_then(|x| x.as_str())
                .filter(|s| !s.is_empty())
                .map(|s| s.to_string())
                .or_else(|| {
                    it.get("parent_guid")
                        .and_then(|x| x.as_str())
                        .filter(|s| !s.is_empty())
                        .map(|s| s.to_string())
                })
                .unwrap_or_else(|| g.clone());
            // [speed] 剧级 guid（优先于季 guid，跨季也能同剧共享倍速）：
            // 飞牛多数版本的 play/info 不带这个字段 → 空串，调用方回退季 guid。
            let series_guid = info
                .get("series_guid")
                .and_then(|x| x.as_str())
                .or_else(|| info.get("seriesGuid").and_then(|x| x.as_str()))
                .or_else(|| it.get("series_guid").and_then(|x| x.as_str()))
                .or_else(|| it.get("seriesGuid").and_then(|x| x.as_str()))
                .map(|s| s.trim().to_string())
                .filter(|s| !s.is_empty())
                .unwrap_or_default();
            // [live] 直播无剧集概念，不写弹幕匹配元数据（避免 uosc_danmaku 空搜）。
            if live_url.is_none() {
                danmaku_shim::write_play_meta(&g, &parent_guid, &media_title, season, episode, t);
            }
            libmpv::trace(&format!(
                "[play/info] ok type={t} 原始={guid} → 拉流用={g} 标题={media_title:?} 系列键={parent_guid}"
            ));
            if matches!(t, "TV" | "Season" | "Collection" | "Directory" | "Folder") {
                return Err(format!(
                    "「{t}」没有可播放的具体媒体 —— 请在选集里点具体一集再播放"
                ));
            }
            // [lc-1615] 历史记录元数据（海报/锚点 id）就地取：play/info 响应里现成，不用二次请求。
            let poster = history::pick_img(it.get("posters"));
            let (tmdb_id, bgm_id) = history::parse_trim_ids(&get_s("trim_id").unwrap_or_default());
            // [lc-1631] 总时长（秒 → 毫秒）：年度报告折算观看量的依据。
            let dur_sec = get_n("duration");
            let duration_ms = if dur_sec > 0 { (dur_sec as u64) * 1000 } else { 0 };
            // [lc-2365] 服务端续播点（顶层 `ts`，秒）。层级见 `PlayResolution::pos_secs` 的注释。
            let pos_secs = play_secs_from_play_info(&info);
            let (media_guid, video_guid, audio_guid, subtitle_guid) = (
                top_s("media_guid"),
                top_s("video_guid"),
                top_s("audio_guid"),
                top_s("subtitle_guid"),
            );
            Ok(PlayResolution {
                play_guid: g,
                media_guid,
                video_guid,
                audio_guid,
                subtitle_guid,
                kind: if live_url.is_some() {
                    "LiveChannel".to_string()
                } else {
                    t.to_string()
                },
                media_title,
                tv_title: tv_title.unwrap_or_default(),
                ep_title,
                poster,
                tmdb_id,
                bgm_id,
                season,
                episode,
                parent_guid,
                series_guid,
                duration_ms,
                pos_secs,
                live_url,
            })
        }
        Err(e) => {
            libmpv::trace(&format!("[play/info] 失败: {e}"));
            Err(format!("获取播放信息失败：{e}"))
        }
    }
}

/// [playlist] 播放列表条目（整季连播用）。
#[derive(Clone)]
pub(crate) struct PlaylistEntry {
    pub(crate) guid: String,
    pub(crate) title: String,
    pub(crate) duration_secs: f64,
    /// [theintrodb] 该集的季/集号（0 = episode/list 未提供）：随 skip-metadata 下发给
    /// smart_skip，使整季连播时每一集都能按自己的集号查片头片尾，而不是沿用起播集。
    pub(crate) season: i64,
    pub(crate) episode: i64,
}

/// [playlist] 拼单集展示标题（`resolve_play_guid` 的 media_title 与整季 #EXTINF 共用）：
/// `剧名 - SxxEyy: 集名`；集名为空时保留 `剧名 - SxxEyy`（不留下裸的 `": "`）；
/// 季集号缺失时退化为 `剧名 - 集名` / `剧名` / 集名。
///
/// 判据是 **集号 > 0**（不是「季号 > 0 且集号 > 0」）：飞牛对部分剧集只给
/// `episode_number`、季号缺省为 0（特别篇/未分季），旧写法会把 `S0E3` 整个丢掉，
/// 弹幕脚本与 uosc 就看不出这是第几集。电影/个人视频的集号是 0，因此不会出现 `S0E0`。
///
/// [title] 拼装前先把剧名/集名转简体：本函数是 `media_title`、整季 `#EXTINF`、
/// `write_play_meta` 展示字段与 PotPlayer 标题的**共同源头**，在这里转换即可一次覆盖，
/// 且格式（`剧名 - S1E3: 集名`）不受影响。`PlayResolution` 里的原始 `tv_title`/
/// `ep_title` 保持繁体原样，继续供弹幕/跳过/历史匹配使用。
pub(crate) fn playlist_episode_title(tv: &str, season: i64, episode: i64, ep_title: &str) -> String {
    let tv = zh::to_simplified(tv.trim());
    let ep_title = zh::to_simplified(ep_title.trim());
    let tv = tv.as_str();
    let ep_title = ep_title.as_str();
    let has_ep = episode > 0;
    let se = if has_ep {
        format!("S{}E{}", season.max(0), episode)
    } else {
        String::new()
    };
    match (tv.is_empty(), has_ep, ep_title.is_empty()) {
        (false, true, false) => format!("{tv} - {se}: {ep_title}"),
        (false, true, true) => format!("{tv} - {se}"),
        (false, false, false) => format!("{tv} - {ep_title}"),
        (false, false, true) => tv.to_string(),
        (true, true, false) => format!("{se}: {ep_title}"),
        (true, true, true) => se,
        (true, false, _) => ep_title.to_string(),
    }
}

/// [playlist] 拉整季集列表（优先命中详情页同一份 10 分钟磁盘缓存，避免重复请求）。
async fn season_episode_values(cfg: &Config, season_guid: &str) -> Result<Vec<Value>, String> {
    let key = format!("detail:episodes:{}", season_guid);
    if let Some(v) = disk_cache::json_get(&key, DETAIL_LIST_TTL_SECS) {
        if let Some(arr) = v.as_array() {
            return Ok(arr.clone());
        }
    }
    let client = fnapi::new_client();
    let path = format!("/v/api/v1/episode/list/{}", season_guid);
    let v = client.call(&cfg.server, &path, "GET", &cfg.token, None).await?;
    disk_cache::json_put(&key, &v);
    Ok(v.as_array().cloned().unwrap_or_default())
}

/// [folder-playlist] 个人视频（type=Video）的**整文件夹连播**取数。
///
/// 背景：个人视频在飞牛侧没有季/集概念，`play/info` 只解析出**当前这一个**文件；
/// 旧实现因此只把它单条塞进播放器 —— 每次播放只能播一个，无法上下集切换。
/// 修复口径（对齐「整季连播」的既有形态）：定位当前文件所属文件夹（Directory），
/// 用 `item/list` 钻取同目录条目，只保留视频文件、按文件名自然排序，
/// 当前文件定位到正确索引，交给 mpv 的多条目 M3U / PotPlayer 面板追加复用。
///
/// 安全边界：父级**必须**是未识别文件夹（Directory/Folder）才枚举；库根/虚拟库的
/// 父 guid 不是文件夹，若照样枚举会把整个媒体库当播放列表 → 直接放弃，保持单条播放。
async fn video_folder_values(
    cfg: &Config,
    res: &PlayResolution,
    original_guid: &str,
) -> Result<Vec<Value>, String> {
    let client = fnapi::new_client();
    // ① 定位所属文件夹 guid：优先 play/info 的 parent_guid；缺失/等于自身时再查 item/detail 兜底。
    let mut folder_guid = res.parent_guid.trim().to_string();
    if folder_guid.is_empty() || folder_guid == res.play_guid || folder_guid == original_guid {
        let key = format!("detail:item:{}", original_guid);
        let detail = if let Some(v) = disk_cache::json_get(&key, DETAIL_LIST_TTL_SECS) {
            v
        } else {
            let v = client
                .call(
                    &cfg.server,
                    &format!("/v/api/v1/item/{}", original_guid),
                    "GET",
                    &cfg.token,
                    None,
                )
                .await?;
            disk_cache::json_put(&key, &v);
            v
        };
        let inner = detail.get("data").unwrap_or(&detail);
        folder_guid = inner
            .get("parent_guid")
            .and_then(|x| x.as_str())
            .or_else(|| inner.get("parentGuid").and_then(|x| x.as_str()))
            .unwrap_or("")
            .trim()
            .to_string();
    }
    if folder_guid.is_empty() {
        return Ok(Vec::new());
    }
    // ② 确认父级确实是文件夹：库根/虚拟库不枚举，避免把整库当播放列表。
    let key = format!("detail:item:{}", folder_guid);
    let parent_detail = if let Some(v) = disk_cache::json_get(&key, DETAIL_LIST_TTL_SECS) {
        v
    } else {
        match client
            .call(
                &cfg.server,
                &format!("/v/api/v1/item/{}", folder_guid),
                "GET",
                &cfg.token,
                None,
            )
            .await
        {
            Ok(v) => {
                disk_cache::json_put(&key, &v);
                v
            }
            Err(_) => return Ok(Vec::new()),
        }
    };
    let ptype = parent_detail
        .get("data")
        .unwrap_or(&parent_detail)
        .get("type")
        .and_then(|x| x.as_str())
        .unwrap_or("");
    if !(ptype == "Directory" || ptype == "Folder") {
        return Ok(Vec::new());
    }
    // ③ 钻取同目录条目（对齐 get_items 文件夹分支：parent_guid + exclude_grouped_video=0）。
    let body = json!({
        "parent_guid": folder_guid,
        "exclude_grouped_video": 0,
        "sort_type": "ASC",
        "sort_column": "sort_title",
        "page_size": 200,
        "page": 1,
        "tags": { "type": ["Movie", "Video"] }
    });
    let v = client
        .call(&cfg.server, "/v/api/v1/item/list", "POST", &cfg.token, Some(body))
        .await?;
    let mut list: Vec<Value> = v
        .get("list")
        .and_then(|x| x.as_array())
        .cloned()
        .unwrap_or_default();
    // 只保留视频文件（滤掉子文件夹/Directory 等）；按文件名自然序，保证集数顺序（2 在 10 前）。
    list.retain(|it| {
        let t = it.get("type").and_then(|x| x.as_str()).unwrap_or("");
        t == "Video" || t == "Movie"
    });
    list.sort_by(|a, b| natural_cmp(&video_sort_key(a), &video_sort_key(b)));
    Ok(list)
}

/// [folder-playlist] 个人视频排序键：文件名（含扩展名）优先，缺省回退 title/name。
/// 集数顺序通常体现在文件名（`01.mp4`、`第2话.mkv`），因此按原始文件名做自然序。
pub(crate) fn video_sort_key(v: &Value) -> String {
    ["file_name", "fileName", "title", "name"]
        .iter()
        .find_map(|k| {
            v.get(*k)
                .and_then(|x| x.as_str())
                .map(str::trim)
                .filter(|s| !s.is_empty())
        })
        .unwrap_or("")
        .to_string()
}

/// [folder-playlist] 去掉最后一个扩展名（仅用于播放列表展示标题）。
pub(crate) fn strip_ext(name: &str) -> String {
    match name.rfind('.') {
        Some(pos) if pos > 0 => name[..pos].to_string(),
        _ => name.to_string(),
    }
}

/// [folder-playlist] 自然序比较：连续数字段按数值大小比较（`ep2` < `ep10`），
/// 其余字符不区分 ASCII 大小写。用于把同目录视频按文件名排出正确集数顺序。
pub(crate) fn natural_cmp(a: &str, b: &str) -> std::cmp::Ordering {
    use std::cmp::Ordering;
    let av: Vec<char> = a.chars().collect();
    let bv: Vec<char> = b.chars().collect();
    let (mut i, mut j) = (0usize, 0usize);
    while i < av.len() && j < bv.len() {
        let (ca, cb) = (av[i], bv[j]);
        if ca.is_ascii_digit() && cb.is_ascii_digit() {
            let si = i;
            while i < av.len() && av[i].is_ascii_digit() {
                i += 1;
            }
            let sj = j;
            while j < bv.len() && bv[j].is_ascii_digit() {
                j += 1;
            }
            let na: String = av[si..i].iter().collect();
            let nb: String = bv[sj..j].iter().collect();
            let ta = na.trim_start_matches('0');
            let tb = nb.trim_start_matches('0');
            let ord = ta.len().cmp(&tb.len()).then_with(|| ta.cmp(tb));
            if ord != Ordering::Equal {
                return ord;
            }
        } else {
            let ord = ca.to_ascii_lowercase().cmp(&cb.to_ascii_lowercase());
            if ord != Ordering::Equal {
                return ord;
            }
            i += 1;
            j += 1;
        }
    }
    (av.len() - i).cmp(&(bv.len() - j))
}

/// [playlist] 构建多条目 M3U 播放列表：每条 = 本机 Go 代理 URL（含 token），
/// `#EXTINF` 标题用于 mpv/PotPlayer 的 media-title 与播放列表面板显示。
///
/// URL 时效说明：这里写入的是 `http://127.0.0.1:22346/api/v1/playvideo/<guid>` 形式的
/// **本机代理地址**，不是源站直链；真正的云盘/网盘直链由 Go 代理在 mpv 请求该条目时
/// 按需解析。因此一次性构建整季列表是安全的（不会提前消耗/过期任何直链），
/// 上下集切换也不需要后端再解析一次。token 失效时由既有 end-file error 链路提示。
pub(crate) fn build_playlist_m3u(cfg: &Config, entries: &[PlaylistEntry]) -> String {
    let mut s = String::from("#EXTM3U\n");
    for e in entries {
        let title = e.title.replace(['\r', '\n'], " ");
        let dur = if e.duration_secs > 0.0 {
            e.duration_secs.round() as i64
        } else {
            -1
        };
        s.push_str(&format!("#EXTINF:{dur},{title}\n"));
        s.push_str(&proxy::play_url(cfg, &e.guid));
        s.push('\n');
    }
    s
}

/// [theintrodb] 组装 smart_skip 的 `skip-metadata` 载荷（guid → 元数据）。
///
/// 键必须与 Lua 侧 `mutils.extract_id_and_query` 的解析结果一致：它从播放地址
/// `/api/v1/playvideo/<guid>?...` 里取 guid。整季播放列表每条都是本机代理 URL，
/// 所以键正好是 `PlaylistEntry::guid`；单条播放则用 `play/info` 返回的 `play_guid`。
///
/// 值：`{ tmdb, season?, episode? }`。tmdb 为空或非数字时返回**空对象** ——
/// 没有 TMDB 锚点就查不到 theintrodb，下发空表不会误触发（Lua 侧 `meta == nil` 时静默等待）。
pub(crate) fn build_skip_metadata(
    tmdb_id: &str,
    current_guid: &str,
    season: i64,
    episode: i64,
    entries: &[PlaylistEntry],
) -> Value {
    build_skip_metadata_with_mal(tmdb_id, 0, current_guid, season, episode, entries)
}

/// 组装 smart_skip 的 `skip-metadata` 载荷，同时支持 TMDB ID（TheIntroDB）与 MAL ID（AniSkip）：
/// 即使 TMDB 彻底落空（`tmdb_id == ""`），只要 `mal_id > 0` 仍可下发 `{ mal, season?, episode? }`
/// 让 mpv 的 `smart_skip` 走 AniSkip 精确跳过 OP/ED。
pub(crate) fn build_skip_metadata_with_mal(
    tmdb_id: &str,
    mal_id: i64,
    current_guid: &str,
    season: i64,
    episode: i64,
    entries: &[PlaylistEntry],
) -> Value {
    let tmdb = tmdb_id.trim();
    let has_tmdb = !tmdb.is_empty() && tmdb.bytes().all(|b| b.is_ascii_digit());
    let has_mal = mal_id > 0;
    let mut map = serde_json::Map::new();
    if !has_tmdb && !has_mal {
        return Value::Object(map);
    }
    let meta = |season: i64, episode: i64| {
        let mut m = serde_json::Map::new();
        if has_tmdb {
            m.insert("tmdb".to_string(), json!(tmdb));
        }
        if has_mal {
            m.insert("mal".to_string(), json!(mal_id));
        }
        // 0 = 未知：省略该键，Lua 侧按「无季集号」查询（电影/单集不拼 S0E0）。
        if season > 0 {
            m.insert("season".to_string(), json!(season));
        }
        if episode > 0 {
            m.insert("episode".to_string(), json!(episode));
        }
        Value::Object(m)
    };
    if entries.is_empty() {
        if !current_guid.is_empty() {
            map.insert(current_guid.to_string(), meta(season, episode));
        }
    } else {
        for e in entries {
            if !e.guid.is_empty() {
                map.insert(e.guid.clone(), meta(e.season, e.episode));
            }
        }
    }
    Value::Object(map)
}

/// [theintrodb] 把 skip 元数据推给 mpv 内的 smart_skip 脚本（fire-and-forget）。
///
/// 用 `script-message skip-metadata <json>` 而不是写配置/重启脚本：
///   · 脚本在 `file-loaded` 时按当前播放地址的 guid 查表，整季列表一次下发即可逐集命中；
///   · 失败（mpv 已退出/管道断开）只影响兜底，不影响播放；
///   · 空表不发，避免无意义的脚本消息。
async fn push_skip_metadata(state: &AppState, payload: Value) {
    // 空对象也要发：脚本侧 `skip_meta_map = meta` 是**整表替换**，
    // 发空表可清掉上一部片的残留，避免换片后仍按旧表查（换集/换片必须同步）。
    if !payload.is_object() {
        return;
    }
    // 先克隆 Arc 再释放锁：command_no_reply 内部可能等待写管道，不占着 state.mpv。
    let session = state.mpv.lock().await.clone();
    if let Some(m) = session {
        m.command_no_reply(json!([
            "script-message",
            "skip-metadata",
            payload.to_string()
        ]))
        .await;
    }
}

/// [lc-105] **页面内播放（B站/爱奇艺式真内嵌）**的直链 + 元信息。
/// 前端把返回的 url 直接喂给页面里的 `<video>` —— 视频成为 DOM 的一部分：
/// 随页面滚动/圆角/裁剪，HTML 控件随便盖，没有窗口套窗口、没有挖洞。
/// 代理吐的是标准 HTTP MP4 且支持 Range（lc-103 修好 guid 之后实测），浏览器可直接播。
/// 浏览器不支持的容器（MKV 等）由前端 onError 回退到 mpv 路径。
/// [lc-1943] 前端延迟采样落盘（`[lat]` 前缀）：会话失效探活等前端埋点写进 anibox.log。
#[tauri::command]
pub fn lat_trace(msg: String) {
    crate::libmpv::trace(&format!("[lat] {msg}"));
}

#[tauri::command]
pub async fn player_source(
    state: State<'_, AppState>,
    app: AppHandle,
    guid: String,
) -> Result<Value, String> {
    let mut cfg = state.config.read().await.clone();
    if cfg.token.is_empty() {
        return Err("未登录".into());
    }
    let res = resolve_play_guid(&app, &state, &mut cfg, &guid, None).await?;
    // [live] 直播直链不走 Go 代理（当前前端未使用本入口，仍保持一致语义）。
    let url = match res.live_url.clone() {
        Some(live) => live,
        None => {
            proxy::ensure(&cfg.proxy_path, &state.proxy_child).await?;
            proxy::play_url(&cfg, &res.play_guid)
        }
    };
    Ok(json!({
        "url": url,
        "guid": res.play_guid,
        "type": res.kind,
    }))
}

#[tauri::command]
pub async fn play_item(
    state: State<'_, AppState>,
    app: AppHandle,
    guid: String,
    media_guid: Option<String>,
    from_start: Option<bool>,
) -> Result<(), String> {
    /* [lc-2597] 网盘条目分流：**播放走既有 `cloud_play`**，用户要求
       「点击播放全部和现有的保持一致」—— 网盘播放本来就有三档画质决策
       （直链续签代理 / 本地 remux / 服务端转码）与续签重连，全部在 cloud_play 里，
       这里只把 guid 拆回 (provider, fileId) 转交。
       剧/季 guid 进来（用户在详情页点「播放」但拿的是剧级 guid）→ 取第一集转交；
       一集都没有则明确报错，不做静默失败。 */
    if let Some(parsed) = cloud_as_fn::parse(&guid) {
        use cloud_as_fn::CloudGuid;
        /* [lc-2601] 目标 = (provider, fileId)；同时带上**刮削好的展示标题**。
           用户报障「播放的标题变成源文件名」—— 原始文件名长这样：
             `[Nekomoe kissaten&LoliHouse] LIAR GAME - 01 [WebRip 1080p HEVC-10bit AAC ASSx2].mkv`
           要做的是把它换成「剧名 - S1E01: 集名」（与飞牛链路同口径）。 */
        let (provider, file_id, display) = match parsed {
            CloudGuid::File { provider, file_id } => {
                let d = cloud_as_fn::play_display_title(&provider, &file_id);
                (provider, file_id, d)
            }
            CloudGuid::Show { provider, title } | CloudGuid::Season { provider, title, .. } => {
                let (p, f) = cloud_as_fn::first_playable(&provider, &title)
                    .ok_or_else(|| format!("「{title}」在网盘里没有可播文件"))?;
                let d = cloud_as_fn::play_display_title(&p, &f);
                (p, f, d)
            }
            CloudGuid::Lib { .. } => return Err("这是媒体库，不是可播放条目".into()),
        };
        let name = cloud_as_fn::file_name(&provider, &file_id).unwrap_or_default();
        return crate::cloud::cloud_play(app, state, provider, file_id, name, None, display)
            .await
            .map(|_| ());
    }
    /* [lc-2614] 媒体服务器条目：走 `emby::play_item_titled`（与网盘页同一套取流实现，
       static 直连原文件 + X-Emby-Token 头 + 自签证书开关）。
       剧/季/电影 guid 进来时先取第一集；标题用「剧名 - S1E05: 集名」，
       不用 Emby 的 Episode.Name（实测常是原始文件名）。 */
    if let Some(parsed) = emby_as_fn::parse(&guid) {
        use emby_as_fn::EmbyGuid;
        let (account, file_id, display) = match parsed {
            EmbyGuid::File { account, item_id } => {
                let d = emby_as_fn::play_display_title(&account, &item_id).await;
                (account, item_id, d)
            }
            EmbyGuid::Show { account, item_id } | EmbyGuid::Season { account, item_id } => {
                let f = emby_as_fn::first_playable(&account, &item_id)
                    .await
                    .ok_or_else(|| "该作品在媒体服务器上没有可播文件".to_string())?;
                let d = emby_as_fn::play_display_title(&account, &f).await;
                (account, f, d)
            }
            EmbyGuid::Lib { .. } => return Err("这是媒体库，不是可播放条目".into()),
        };
        let name = emby_as_fn::file_name(&account, &file_id).await.unwrap_or_default();
        return crate::emby::play_item_titled(
            &app,
            &state,
            &account,
            &file_id,
            &name,
            display.as_deref(),
        )
        .await
        .map(|_| ());
    }
    let mut cfg = state.config.read().await.clone();
    if cfg.token.is_empty() {
        return Err("未登录".into());
    }

    // [lc-1551] 顺序重排：**mpv 先起来**，网络准备全部并行。
    //
    // 实测耗时（anibox.log）：launch 开始 → file-loaded 共 3.26s，而 mpv 自报的
    // 加载只用 292ms、spawn 只用 259ms ⇒ 约 3s 全花在「等网络」（resolve_play_guid
    // 要飞牛 API 往返解析出真正的 Episode guid；probe 要等 Go 代理给出可播流）。
    // 原实现把这些**串行放在启动 mpv 之前**，用户点击后要干等数秒才看到窗口。
    //
    // 现在：点击 → 立刻拉起 mpv 窗口（用户马上有反馈）→ 同时并行解析 guid /
    // 起代理 / 预检直链 → 全部就绪后 loadfile。失败则回滚（关掉刚起的空窗）。
    // 保留 lc-109 的原意：失败仍给明确错误，而不是"开个空窗干等着"。
    let _ = app.emit("mpv-load", json!({ "phase": "start" }));

    // [lc-1551] 阶段计时：每步都记一条，下次「还慢」时有数可查（不再靠猜）。
    let t_play = std::time::Instant::now();
    let stage = |name: &str| {
        libmpv::trace(&format!("[play/stage] {name} @ {}ms", t_play.elapsed().as_millis()));
    };

    // ① [lc-1559] **先解析，再启动 mpv（URL 直接放进命令行）**——起播零 IPC 依赖。
    //
    // 为什么不再"先起窗口再 loadfile"：实测（stage 日志）mpv 启动/加载头几秒内
    // 事件循环被脚本、滤镜、D3D 初始化占住，**任何经 IPC 发送的命令都会卡到秒级**
    // （loadfile/no-reply 写管道也会阻塞）——这是 mpv --input-ipc-server 的固有行为，
    // 不是我们锁的问题（换 spawn_blocking 也一样卡）。
    //
    // 原项目（主仓库 mpv.ts）本来就是**先拼好 M3U8 播放列表、再把文件路径交给 mpv
    // 启动参数**——mpv 一启动就开始播，全程不依赖 IPC。本仓库 lc-106 改独立窗口时
    // 引入了"先 idle 启动 + IPC loadfile"的形态，正是本次一系列起播卡顿的根源。
    //
    // 现在回归主仓库形态：
    //   解析 guid（飞牛 API）→ 写单条目 M3U8（#EXTINF 标题 → media-title → 弹幕链）
    //   → mpv 命令行直接带该 M3U8 ⇒ 窗口出现即开始加载，无 idle 空窗。
    let res = resolve_play_guid(&app, &state, &mut cfg, &guid, media_guid.as_deref()).await?;
    stage("guid-resolved");
    // [live] 直播直链：不经 Go 代理，也不回传进度（直播没有 media_guid/duration）。
    let is_live = res.live_url.is_some();
    if is_live {
        fnos_progress::begin("", "");
    } else {
        // [progress] 起播即记住这一集的流 guid：首帧进度回传时无需再发一次 play/info。
        fnos_progress::remember(fnos_progress::PlayMeta {
            item_guid: res.play_guid.clone(),
            media_guid: res.media_guid.clone(),
            video_guid: res.video_guid.clone(),
            audio_guid: res.audio_guid.clone(),
            subtitle_guid: res.subtitle_guid.clone(),
        });
        // 退出兜底跟踪器：series guid = 本地历史记录键（下面 history::record 用的同一个 guid）。
        //
        // [speed] 同时算一个**剧级倍速键**（与 history 去重键同一套规则）：
        // 同一部剧的所有集共用一个键 → 任意一集调的倍速，切到同剧其它集沿用；
        // 换剧则用该剧自己的记录（无记录回 1.0）。拿不到剧级标识（直播 / 本地文件 /
        // 在线源）时为空串 → playback_speed 不持久化，保持 1.0。
        //   · guid 用 play/info 解析出的实际条目 guid（电影 = 自身）；
        //   · title 只取「剧名」层级（tv_title → 顶层 media_title），绝不用集标题 ——
        //     否则同剧各集会被拆成不同键，又退回「按集」。
        let speed_key = if !res.series_guid.is_empty() {
            // 有剧级 guid（跨季同一部剧）→ 最精确的剧级键。
            format!("series:{}", res.series_guid)
        } else {
            history::series_key_from_parts(
                &res.play_guid,
                &res.parent_guid,
                &res.kind,
                &res.tmdb_id,
                &res.bgm_id,
                if !res.tv_title.is_empty() {
                    &res.tv_title
                } else {
                    &res.media_title
                },
            )
        };
        fnos_progress::begin_with_speed_key(&guid, &res.play_guid, &speed_key);
    }
    let direct_url = if let Some(live) = res.live_url.clone() {
        live
    } else {
        // 同步缓存最新 NAS 增强服务配置，供 127.0.0.1:22347 本地服务在 mpv 切集/加载时读取 NAS 片头片尾
        nas_service::cache_runtime_config(&cfg);
        // 起播前幂等确保纯 Rust 弹幕本地服务（127.0.0.1:22347）与最新配置已就绪，
        // 避免 mpv Lua 自动补源时连不上或读到过期配置。
        let _ = danmaku_shim::write_danmu_config(&cfg);
        let _ = danmaku_shim::ensure(&cfg.mpv_path, &state.danmaku_child, "rust").await;
        proxy::ensure(&cfg.proxy_path, &state.proxy_child).await?;
        stage("proxy-ready");
        proxy::play_url(&cfg, &res.play_guid)
    };

    let display_title: String = res
        .media_title
        .replace(['\u{300E}', '\u{300F}', '\u{300C}', '\u{300D}', '\u{3010}', '\u{3011}', '\u{3014}', '\u{3015}', '\u{300A}', '\u{300B}', '\u{3008}', '\u{3009}', '\u{201C}', '\u{201D}', '\u{0027}', '\u{2019}'], "")
        .trim()
        .to_string();

    // 播放列表：剧集 → 拉整季 `episode/list` 构建多条目列表；电影/单集/列表拉取失败 →
    // 回退单条目（行为与修复前一致，确保单集电影不受影响）。
    let (kind, _player_path) = player::resolve_player(&cfg)?;
    let mut entries: Vec<PlaylistEntry> = Vec::new();
    let mut start_index = 0usize;
    // [lc-1841/lc-2365] 起播集续播点，**优先级照参考实现**
    // （`Fntv-Plus/src/main/handlers/plugins/media.ts` 的「续播修复」段）：
    //   ① `play/info` 顶层 `ts` —— 被点击集的真实进度（服务端只在这里回填）；
    //   ② `episode/list` 每集的 `ts` —— 往往没回填（只有 watched 标记），仅作兜底；
    // 顺序反过来的话，列表里那条陈旧值会顶掉真实进度。
    let restart = from_start.unwrap_or(false);
    let mut resume_secs = 0.0f64;
    if !is_live {
        if restart {
            // 「从头开始播放」：先归零飞牛服务端播放进度（对齐网页端 POST /play/record ts=0），
            // 并强制本地起播位置为 0，避免后续 episode/list 旧进度顶回。
            let client = fnapi::new_client();
            let _ = client
                .call(
                    &cfg.server,
                    "/v/api/v1/play/record",
                    "POST",
                    &cfg.token,
                    Some(json!({
                        "media_guid": res.media_guid,
                        "item_guid": res.play_guid,
                        "ts": 0,
                    })),
                )
                .await;
            resume_secs = -1.0;
        } else {
            resume_secs = res.pos_secs;
            // 若已连接 AniBox NAS 增强服务并开启自动跳过片头，且当前为新集起播（进度 < 5s），
            // 快速拉取 NAS 本地片头分析结果并直接跳到片头结束点。
            if resume_secs < 5.0
                && res.kind == "Episode"
                && cfg.nas_service_enabled
                && cfg.nas_service_use_skip
                && cfg.nas_service_auto_skip_intro
            {
                if let Some(seg) = nas_service::fetch_segments_quick(&cfg, &res.play_guid).await {
                    if seg.intro_end > 5.0 && (seg.duration <= 0.0 || seg.intro_end < seg.duration * 0.5) {
                        libmpv::trace(&format!(
                            "[nas-skip] 命中 NAS 片头分段 [{:.1}s ~ {:.1}s]，自动从 {:.1}s 起播",
                            seg.intro_start, seg.intro_end, seg.intro_end
                        ));
                        resume_secs = seg.intro_end;
                    }
                }
            }
        }
    }
    if res.kind == "Episode" && !res.parent_guid.is_empty() {
        match season_episode_values(&cfg, &res.parent_guid).await {
            Ok(list) if list.len() > 1 => {
                for ep in &list {
                    let g = ep
                        .get("guid")
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .trim()
                        .to_string();
                    if g.is_empty() {
                        continue;
                    }
                    // [lc-2365] 只在①取不到且非从头播放时才用列表里的 ts（见上方优先级说明）
                    if !restart && resume_secs <= 0.0 && (g == res.play_guid || g == guid) {
                        resume_secs = ep.get("ts").and_then(|v| v.as_f64()).unwrap_or(0.0);
                    }
                    // [title] 逐集字段兼容：飞牛 `episode/list` 各版本字段名不一致
                    // （snake_case / camelCase），集标题还可能只在 `name` / `file_name` 上。
                    // 取不到时按「缺省」处理：季号回落起播集的季号，集号/集名留空
                    // （宁可只显示剧名，也不要凭空造一个集号去喂 skip-metadata）。
                    let num_of = |keys: &[&str]| -> Option<i64> {
                        keys.iter().find_map(|k| {
                            ep.get(*k).and_then(|v| {
                                v.as_i64().or_else(|| {
                                    v.as_str().and_then(|s| s.trim().parse::<i64>().ok())
                                })
                            })
                        })
                    };
                    let se = num_of(&["season_number", "seasonNumber"]).unwrap_or(res.season);
                    let no = num_of(&["episode_number", "episodeNumber"]).unwrap_or(0);
                    let t = ["title", "name", "file_name", "fileName"]
                        .iter()
                        .find_map(|k| {
                            ep.get(*k)
                                .and_then(|v| v.as_str())
                                .map(str::trim)
                                .filter(|s| !s.is_empty())
                        })
                        .unwrap_or("")
                        .to_string();
                    let dur = ep
                        .get("duration")
                        .and_then(|v| v.as_f64())
                        .unwrap_or(0.0);
                    entries.push(PlaylistEntry {
                        guid: g,
                        title: playlist_episode_title(&res.tv_title, se, no, &t),
                        duration_secs: dur,
                        season: se,
                        episode: no,
                    });
                }
                // 定位被点击的那一集：play/info 返回的 guid 与 episode/list 的 guid 通常一致；
                // 两者任一命中即可。找不到就整季回退单集，避免"点了 A 却从第 1 集播"。
                match entries
                    .iter()
                    .position(|e| e.guid == res.play_guid)
                    .or_else(|| entries.iter().position(|e| e.guid == guid))
                {
                    Some(idx) => start_index = idx,
                    None => {
                        libmpv::trace("[playlist] 当前集不在 episode/list 中，回退单集播放");
                        entries.clear();
                    }
                }
            }
            Ok(_) => {}
            Err(e) => libmpv::trace(&format!("[playlist] 拉取整季集列表失败，回退单集: {e}")),
        }
    } else if res.kind == "Video" && !is_live {
        // [folder-playlist] 个人视频：把「当前文件所在文件夹」里的全部视频建成播放列表，
        // 当前文件定位到正确索引（可上下集切换）。修复前只把单个文件塞进播放器。
        match video_folder_values(&cfg, &res, &guid).await {
            Ok(list) if list.len() > 1 => {
                for it in &list {
                    let g = it
                        .get("guid")
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .trim()
                        .to_string();
                    if g.is_empty() {
                        continue;
                    }
                    let t = strip_ext(&video_sort_key(it));
                    let dur = it.get("duration").and_then(|v| v.as_f64()).unwrap_or(0.0);
                    entries.push(PlaylistEntry {
                        guid: g,
                        // 个人视频没有季/集号：`playlist_episode_title("",0,0,名)` 只留文件名。
                        title: playlist_episode_title("", 0, 0, &t),
                        duration_secs: dur,
                        season: 0,
                        episode: 0,
                    });
                }
                match entries
                    .iter()
                    .position(|e| e.guid == res.play_guid)
                    .or_else(|| entries.iter().position(|e| e.guid == guid))
                {
                    Some(idx) => start_index = idx,
                    None => {
                        libmpv::trace("[playlist] 当前视频不在文件夹列表中，回退单集播放");
                        entries.clear();
                    }
                }
            }
            Ok(_) => {}
            Err(e) => libmpv::trace(&format!("[playlist] 拉取文件夹视频列表失败，回退单集: {e}")),
        }
    }
    let multi = entries.len() > 1;
    // [lc-2365] 走到这里说明整季列表没命中起播集（或本来就不是剧集）：resume_secs 已在
    // 上面用 `play/info` 顶层 ts 预置为本集进度，这里只兜「电影 / 单人视频」那条路径
    // ——它同样走 res.pos_secs，所以此处不再重复赋值，只保留一句可查的 trace。
    if !is_live && !restart && resume_secs <= 0.0 && res.pos_secs > 0.0 {
        resume_secs = res.pos_secs;
    }

    // 自带 mpv：多条目 M3U（自然顺序 + --playlist-start 定位），单条沿用原单条目 M3U8；
    // PotPlayer：一律播「点击集」的代理直链（relay 包可读名）。
    //
    // [lc-1751] 旧版在 PotPlayer 多集时把**本地 m3u 文件路径**交给 player::launch ——
    // launch_potplayer 会把它注册进本地 relay，relay 再拿 reqwest 去取 `C:\...\anibox-playlist.m3u`
    // 这种 Windows 路径 → reqwest URL 构建直接报错 → 每个请求都 502，PotPlayer 窗口报
    // 「服务已关闭或地址错误」（真机日志：19 连发 `转发失败 … builder error for url`）。
    // 对标原项目 Fntv-Plus potplayer.ts（lc-297）：PotPlayer 起播只带**单集** shim URL，
    // 其余集在窗口就绪后用 `/Current /add` 追加进面板（见下方 panel append），从不喂 m3u 文件。
    let mut playlist_start: Option<usize> = None;
    let url = if is_live {
        // [live] 直播：直链原样交给播放器（mpv 自己跟随 302 拉 HLS；
        // PotPlayer 由 player::launch 的 direct 分支跳过 relay）。
        direct_url.clone()
    } else if kind == "potplayer" {
        // [lc-1751] PotPlayer（单集/多集一致）：播「点击集」的代理直链（launch 内经 relay
        // 包可读名 URL）；整季面板其余集在起播后经 `/Current /add` 追加（见下方 panel append）。
        direct_url.clone()
    } else if multi {
        let path = std::env::temp_dir().join("anibox-playlist.m3u");
        let m3u = build_playlist_m3u(&cfg, &entries);
        std::fs::write(&path, m3u).map_err(|e| format!("写播放列表失败: {e}"))?;
        playlist_start = Some(start_index);
        path.to_string_lossy().to_string()
    } else {
        let m3u8_path = std::env::temp_dir().join("anibox-play.m3u8");
        let m3u8 = format!("#EXTM3U\n#EXTINF:-1,{}\n{}\n", display_title, direct_url);
        std::fs::write(&m3u8_path, m3u8).map_err(|e| format!("写播放列表失败: {e}"))?;
        m3u8_path.to_string_lossy().to_string()
    };
    stage(if multi { "playlist-prepared" } else { "url-prepared" });

    // ② 统一入口：mpv 内部复用会话/新建；PotPlayer 逐集拉起。
    let duration_secs = if res.duration_ms > 0 {
        res.duration_ms as f64 / 1000.0
    } else {
        0.0
    };
    // [lc-1751] PotPlayer 的 relay 可读名（PotPlayer 把 URL 末段当标题显示）：多集时用
    // 「剧名 - S01E03: 集标题」逐集形态（对标原项目 shim 名），其余沿用剧名。
    let player_title = if kind == "potplayer" && !is_live && multi {
        entries
            .get(start_index)
            .map(|e| e.title.clone())
            .unwrap_or_else(|| display_title.clone())
    } else {
        display_title.clone()
    };
    let launch_res = player::launch(
        &app,
        &state,
        &cfg,
        &url,
        &player_title,
        resume_secs,
        duration_secs,
        None,
        &[],
        playlist_start,
        is_live,
    )
    .await;
    stage("player-launched");

    // [lc-2304] 起播后异步查一次清晰度档位：多档才在 mpv 底栏显示切换按钮。
    // 放这里（launch 已返回）而不是起播前，避免多打一次网络往返拖慢起播；
    // 直播没有 quality 概念，跳过。
    if !is_live {
        player::spawn_push_qualities(&app, &cfg, &res.play_guid);
        player::spawn_push_versions(&app, &cfg, &res.play_guid, &res.media_guid);
    }

    // [lc-1615] 落一笔本机播放历史（观影记录页数据源）：走到这里 = 已解析出可播地址并
    // 交给播放器（URL 已在启动参数里，mpv 一启动即开始加载）。
    // [lc-1710] 先记录、后传播播放器错误：mpv 的 IPC 连接超时（mpv.rs）或 PotPlayer
    // 启动失败时，用户其实已经看到播放窗口/已起播，若因 `?` 提前返回就会丢记录 ——
    // 新规则要求「只要起播就必须有观影记录」，故此处不再受 launch 结果影响。
    history::record(
        &app,
        history::WatchRecord {
            // 条目 guid：仅用于回填对位/打开详情；去重由 history 内部按剧级 series_key 完成
            guid: guid.clone(),
            title: if !res.tv_title.is_empty() {
                res.tv_title.clone()
            } else if !res.ep_title.is_empty() {
                res.ep_title.clone()
            } else {
                res.media_title.clone()
            },
            episode: history::episode_label(res.season, res.episode),
            poster: res.poster.clone(),
            tmdb_id: res.tmdb_id.clone(),
            bgm_id: res.bgm_id.clone(),
            media_type: res.kind.clone(),
            played_at: history::now_ms(),
            source: "fnos".into(),
            source_name: String::new(),
            parent_guid: res.parent_guid.clone(),
            // [lc-1631] 起播时能拿到的真实字段：条目总时长。实际观看时长（watched_ms）
            // 要播完才知道 → 留 0，由前端会话计时在播放结束回填（record_watch_session）。
            duration_ms: res.duration_ms,
            watched_ms: 0,
            progress: 0.0,
            finished: false,
            ..Default::default()
        },
    );
    // 记录已落盘，再决定是否向调用方报播放器启动错误。
    launch_res?;

    // [lc-1751] PotPlayer 整季面板追加（对标 Fntv-Plus potplayer.ts populatePlaylistPanel，
    // lc-297）：起播只带点击集；窗口就绪后把其余集以可读名 relay URL 经 `/Current /add`
    // 追加进 PotPlayer 播放列表面板 —— 面板显示整季、本集播完由 PotPlayer 顺序连播。
    // 库内播放经 Go 代理自带鉴权（token 在 URL 里），relay 目标无需额外播放头。
    // 延时 + 代次号双保险：窗口未就绪时 /Current 会丢；用户已切下一部时追加必须放弃。
    if kind == "potplayer" && multi && !is_live {
        let pot_gen = player::potplayer_generation();
        if let Some(cur) = entries.get(start_index) {
            potplayer_track::update_initial_episode_meta(
                pot_gen,
                &cur.guid,
                &history::episode_label(cur.season, cur.episode),
                cur.duration_secs,
            );
        }
        let urls: Vec<String> = player::panel_append_order(entries.len(), start_index)
            .into_iter()
            .filter_map(|i| entries.get(i))
            .map(|e| {
                let upstream = proxy::play_url(&cfg, &e.guid);
                let id = player::relay_register(player::RelayTarget {
                    url: upstream.clone(),
                    headers: player::HttpHeaders::default(),
                });
                potplayer_track::register_episode(
                    pot_gen,
                    potplayer_track::PotEpisode {
                        relay_id: id.clone(),
                        upstream_url: upstream,
                        item_guid: e.guid.clone(),
                        display_stem: player::sanitize_display_name(&e.title),
                        episode_label: history::episode_label(e.season, e.episode),
                        duration_secs: e.duration_secs,
                    },
                );
                player::relay_url_named_ext(&id, &e.title, "mp4")
            })
            .collect();
        if !urls.is_empty() {
            crate::libmpv::trace(&format!(
                "[playlist] PotPlayer 面板追加安排：{} 集（点击集={}）",
                urls.len(),
                start_index
            ));
            player::schedule_potplayer_panel_append(
                _player_path.clone(),
                urls,
                pot_gen,
            );
        }
    }

    // [theintrodb] 真实接入：把「guid → TMDB/季/集」下发给 mpv 内的 smart_skip 脚本。
    //
    // 触发链：这里 `script-message skip-metadata` → `scripts/smart_skip/main.lua`
    // 的 `register_script_message('skip-metadata')` → 写入 `skip_meta_map` →
    // `file-loaded` 时 `load_server_config` 在飞牛无跳过数据的情况下调用
    // `try_theintrodb_fallback` → `api.get_theintrodb` 请求 v4 `/media?tmdb_id=...`。
    //
    // 整季播放列表一次下发全部集：mpv 自动切集时 `path` 变成下一条代理 URL，
    // Lua 按 guid 查表自然取到新一集的季集号，不会沿用上一集。
    // 失败安全：消息只是「尽力而为」，mpv 未就绪/已退出都只影响兜底，不影响播放。
    if kind == "mpv" && !is_live {
        let payload = build_skip_metadata(
            &res.tmdb_id,
            &res.play_guid,
            res.season,
            res.episode,
            &entries,
        );
        push_skip_metadata(&state, payload).await;

        // 后台异步补齐 AniSkip 所需的 MAL ID（以及无 TMDB 条目时顺带尝试桥接 TMDB ID），
        // 不阻塞起播；命中后再次推送 skip-metadata，唤醒 smart_skip 的 AniSkip/TheIntroDB 兜底。
        let app_skip = app.clone();
        let tmdb_orig = res.tmdb_id.clone();
        let bgm_orig = res.bgm_id.clone();
        let play_guid = res.play_guid.clone();
        let season_no = res.season;
        let ep_no = res.episode;
        let is_movie = res.kind == "Movie";
        let play_title = if !res.tv_title.is_empty() {
            res.tv_title.clone()
        } else {
            res.media_title.clone()
        };
        let entries_bg = entries.clone();
        tokio::spawn(async move {
            // 若已知 bgm_id，先取 BGM 日文原名提高 AniList/Fribb 桥接命中率
            let mut orig_title = String::new();
            if let Ok(bid) = bgm_orig.trim().parse::<i64>() {
                if bid > 0 {
                    if let Ok(sub) = crate::bgm::bgm_subject(bid).await {
                        orig_title = sub
                            .get("name")
                            .and_then(|x| x.as_str())
                            .unwrap_or("")
                            .trim()
                            .to_string();
                    }
                }
            }
            let (mal_id, resolved_tmdb) = crate::anime_ids::resolve_skip_ids_for_play(
                &tmdb_orig,
                season_no,
                is_movie,
                &play_title,
                &orig_title,
            )
            .await;
            if mal_id > 0 || (tmdb_orig.trim().is_empty() && !resolved_tmdb.is_empty()) {
                let next_payload = build_skip_metadata_with_mal(
                    &resolved_tmdb,
                    mal_id,
                    &play_guid,
                    season_no,
                    ep_no,
                    &entries_bg,
                );
                if next_payload.is_object() {
                    let st = app_skip.state::<AppState>();
                    let session = st.mpv.lock().await.clone();
                    if let Some(m) = session {
                        m.command_no_reply(json!([
                            "script-message",
                            "skip-metadata",
                            next_payload.to_string()
                        ]))
                        .await;
                    }
                }
            }
        });
    }

    // ③ [lc-1557] probe 只在后台跑，**不挡起播**。
    //
    // probe 会对代理直链发一次真实 GET —— NAS/网络慢时要等 20s（reqwest 超时上限），
    // 期间用户对着 idle 品牌页干等。现在 loadfile 的入口是**本地 m3u8 文件**（秒开），
    // mpv 打开内层直链失败时本就会走 end-file error → 我们已有的错误展示链路，
    // probe 的"提前报错"价值不再值得它挡路。
    //
    // 两条路谁先到都行：probe 若先于 mpv 发现代理 500，照样把代理给的明确文案 emit 给前端。
    // [live] 直播不预检：源是持续流/302 网关，GET 预检没有意义，还可能误报错误。
    if !is_live {
        let probe_url = direct_url.clone();
        let app2 = app.clone();
        tokio::spawn(async move {
            if let Err(e) = proxy::probe(&probe_url).await {
                libmpv::trace(&format!("[probe] 直链预检失败: {e}"));
                let _ = app2.emit(
                    "mpv-load",
                    json!({ "phase": "error", "error": format!("直链预检失败：{e}") }),
                );
            }
        });
    }
    stage("probe-spawned");

    // 在线源站点头的清理由 player::launch 的复用分支负责（fire-and-forget），这里不再直接操作会话。
    Ok(())
}

// [lc-100] 自绘浮层控制条（bar.html / playerbar 窗口）已**整体删除**。
// 它从 lc-090 起就默认关闭且架构上无法被唤起（视频区内鼠标归 mpv），属于纯死代码：
// 一个额外窗口 + 一个额外页面 + 一条懒创建路径，还曾经自己冒出来（lc-090 的 bug）。
// 底栏统一由 mpv 原生 uosc 提供；需要的话从 git 历史里取回（lc-099 之前的版本）。

/// [lc-2305] 切换清晰度（照抄 FlyNarwhal 的 switchURL 流程）。
///
/// 由前端收到 `anibox-quality-switch` 事件后调用 —— 必须走普通命令线程，
/// 不能在上面的 mpv IPC 读线程里做（要发多条 IPC 命令等回包，自己等自己会死锁）。
///
/// `height = 0` 或等于最高档 → 回原始文件直读（不触发转码）；
/// 其它档 → 建 HLS 转码会话，拿到 play_link 后 loadfile。
#[tauri::command]
pub async fn apply_quality_switch(
    app: AppHandle,
    state: State<'_, AppState>,
    height: i64,
) -> Result<(), String> {
    let cfg = state.config.read().await.clone();
    // [lc-2307] 诊断：确认命令真的被调用、以及 meta 查得怎样
    libmpv::trace(&format!("[quality] apply_quality_switch 被调用 height={height}"));
    // 当前正在播的条目 guid（切换后要重新打开同一条）
    let item_guid = match fnos_progress::current_meta() {
        Some(m) => {
            libmpv::trace(&format!(
                "[quality] current_meta 命中 item_guid={} media_guid={} video_guid={}",
                m.item_guid, m.media_guid, m.video_guid));
            m.item_guid
        }
        None => {
            libmpv::trace("[quality] current_meta 返回 None → 无法切换");
            return Err("当前没有可切换的播放会话".into());
        }
    };

    // 记住当前位置：切档要重新 loadfile，不能把进度丢掉。
    // 直接从 mpv 读（tracker 里的 pos 是异步回传的，可能滞后几百毫秒）。
    let (pos, dur) = {
        let sess = {
            let slot = state.mpv.lock().await;
            slot.as_ref().cloned()
        };
        match sess {
            Some(s) => {
                // [lc-2319] `command()` 回的是**整个响应对象**
                // `{"data":<值>,"error":"success","request_id":N}`，直接 `as_f64()`
                // 永远拿到 None → pos/dur 恒为 0 → 切档重新 loadfile 时
                // `resume=0 dur=0`（实测日志正是这个），用户看到「切完画质从头播」。
                // 必须取 `.data`（lc-2314 修 media-title 时踩过同一个坑）。
                let get_num = |v: Value| -> f64 {
                    v.get("data").and_then(|d| d.as_f64()).unwrap_or(0.0)
                };
                let pos = s
                    .command(json!(["get_property", "time-pos"]))
                    .await
                    .map(get_num)
                    .unwrap_or(0.0);
                let dur = s
                    .command(json!(["get_property", "duration"]))
                    .await
                    .map(get_num)
                    .unwrap_or(0.0);
                crate::libmpv::trace(&format!(
                    "[quality] 记住当前位置 pos={pos:.1}s dur={dur:.1}s（切档后 resume）"
                ));
                (pos, dur)
            }
            None => (0.0, 0.0),
        }
    };

    let (url, need_reload) =
        player::switch_quality(&app, &state, &cfg, &item_guid, height, pos).await?;

    if need_reload {
        // [lc-2313] 切档要**沿用当前标题**：传空串会把 force-media-title 设成
        // ""，mpv 随即退回用 URL 当标题 → 标题变成一长串
        // 「192.168.1.10:17777&cookie=Trim-MC-token=...」（实测就是这个乱码）。
        let cur_title = {
            let slot = state.mpv.lock().await;
            match slot.as_ref() {
                Some(sess) => sess
                    .command(json!(["get_property", "media-title"]))
                    .await
                    .ok()
                    // [lc-2314] command() 回的是整个响应对象
                    // {"data":"标题","error":"success","request_id":N}，
                    // 直接 as_str() 永远是 None → 标题被写成空串 → mpv 用 URL 当标题。
                    // 必须取 .data。
                    .and_then(|v| {
                        v.get("data")
                            .and_then(|d| d.as_str())
                            .map(str::to_string)
                    })
                    .unwrap_or_default(),
                None => String::new(),
            }
        };
        // 换流（直链 ↔ 转码）：必须重新 loadfile，resume 用当前位置。
        player::launch(
            &app,
            &state,
            &cfg,
            &url,
            &cur_title,
            pos,
            dur,
            None,
            &[],
            None,
            false,
        )
        .await?;
    } else {
        // [lc-2307] 原地换档（media.resetQuality）：同一个 m3u8，服务端已换参数。
        // 飞鲸也是只更新状态、不重开流 —— reload 反而会打断播放并丢缓冲。
        libmpv::trace("[quality] 原地换档完成（不重开流）");
    }

    // 切完把当前档位写回（底栏图标/tooltip 跟着变）
    let sess = {
        let slot = state.mpv.lock().await;
        slot.as_ref().cloned()
    };
    if let Some(sess) = sess {
        let _ = sess
            .command_no_reply(json!(["set", "user-data/anibox/quality", height.to_string()]))
            .await;
    }
    // [lc-2310] 日志必须反映**实际走的路径**，不能按 height 瞎猜 ——
    // 上一版这里写 height<=0 判"原画直读"，导致用户点 540 也打印
    // 「已切到 540p（HLS 转码）」，而真正执行的是原画分支，排查时被这条
    // 假日志带偏了一整轮。
    libmpv::trace(&format!(
        "[quality] 切换流程结束 height={height} reload={need_reload}（{}）",
        if need_reload { "已重新起播" } else { "原地生效" }
    ));
    Ok(())
}

/// 播放器底栏「切换版本」命令（由前端收到 `anibox-version-switch` 事件后调用）：
/// 按选中的 `media_guid` 重新调用飞牛 `play/info` 绑定新版本流，保留当前播放进度原位续播，
/// 并同步刷新清晰度档位与底栏选中态。
#[tauri::command]
pub async fn apply_version_switch(
    app: AppHandle,
    state: State<'_, AppState>,
    media_guid: String,
) -> Result<(), String> {
    let target_mg = media_guid.trim().to_string();
    if target_mg.is_empty() {
        return Err("缺少目标版本 media_guid".into());
    }
    let mut cfg = state.config.read().await.clone();
    let meta = fnos_progress::current_meta().ok_or_else(|| "当前没有可切换版本的播放会话".to_string())?;
    let item_guid = meta.item_guid.clone();
    if meta.media_guid == target_mg {
        libmpv::trace(&format!("[version] 目标版本与当前一致，跳过重复切换 media_guid={target_mg}"));
        return Ok(());
    }
    libmpv::trace(&format!(
        "[version] apply_version_switch item_guid={item_guid} {} -> {target_mg}",
        meta.media_guid
    ));

    // 读取当前播放进度与标题，切版本后无缝续播
    let (pos, dur, cur_title) = {
        let sess = {
            let slot = state.mpv.lock().await;
            slot.as_ref().cloned()
        };
        match sess {
            Some(s) => {
                let get_num = |v: Value| -> f64 {
                    v.get("data").and_then(|d| d.as_f64()).unwrap_or(0.0)
                };
                let pos = s
                    .command(json!(["get_property", "time-pos"]))
                    .await
                    .map(get_num)
                    .unwrap_or(0.0);
                let dur = s
                    .command(json!(["get_property", "duration"]))
                    .await
                    .map(get_num)
                    .unwrap_or(0.0);
                let title = s
                    .command(json!(["get_property", "media-title"]))
                    .await
                    .ok()
                    .and_then(|v| v.get("data").and_then(|d| d.as_str()).map(str::to_string))
                    .unwrap_or_default();
                let _ = s
                    .command_no_reply(json!(["show-text", "正在切换版本…", "2500"]))
                    .await;
                (pos, dur, title)
            }
            None => (0.0, 0.0, String::new()),
        }
    };

    // 绑定新版本 media_guid 到飞牛服务端 play/info
    let res = resolve_play_guid(&app, &state, &mut cfg, &item_guid, Some(&target_mg)).await?;
    fnos_progress::remember(fnos_progress::PlayMeta {
        item_guid: res.play_guid.clone(),
        media_guid: res.media_guid.clone(),
        video_guid: res.video_guid.clone(),
        audio_guid: res.audio_guid.clone(),
        subtitle_guid: res.subtitle_guid.clone(),
    });

    proxy::ensure(&cfg.proxy_path, &state.proxy_child).await?;
    let base_url = proxy::play_url(&cfg, &res.play_guid);
    let url = format!("{base_url}&ver={}", urlencoding::encode(&target_mg));
    let title = if !cur_title.is_empty() {
        cur_title
    } else {
        res.media_title.clone()
    };

    player::launch(
        &app,
        &state,
        &cfg,
        &url,
        &title,
        pos,
        dur,
        None,
        &[],
        None,
        false,
    )
    .await?;

    let sess = {
        let slot = state.mpv.lock().await;
        slot.as_ref().cloned()
    };
    if let Some(sess) = sess {
        let _ = sess
            .command_no_reply(json!(["set", "user-data/anibox/version", target_mg.clone()]))
            .await;
        let _ = sess
            .command_no_reply(json!(["set", "user-data/anibox/quality", "0"]))
            .await;
        let _ = sess
            .command_no_reply(json!(["show-text", "已切换版本", "2500"]))
            .await;
    }
    // 切换版本后刷新清晰度档位与版本选中状态
    player::spawn_push_qualities(&app, &cfg, &res.play_guid);
    player::spawn_push_versions(&app, &cfg, &res.play_guid, &res.media_guid);
    libmpv::trace(&format!(
        "[version] 切换完成 item_guid={} media_guid={} resume={pos:.1}s",
        res.play_guid, res.media_guid
    ));
    Ok(())
}

#[tauri::command]
pub async fn player_stop(app: AppHandle, state: State<'_, AppState>) -> Result<(), String> {
    // [lc-2123] 停止播放即清空短剧连播队列：否则用户关掉短剧后去看飞牛/云盘，
    // mpv 的 time-pos 观察回调仍会拿旧短剧的（剧, 集）把**别人的进度写进短剧历史**
    // （current_playing 会一直返回最后那部短剧）。必须在 stop 后立刻清。
    #[cfg(not(feature = "store"))]
    duanju::clear_auto_next();
    nas_duanju::clear_queue();
    // mpv：回 idle（实例保留）；PotPlayer：无 IPC，直接结束进程并补 ended 事件。
    player::stop_all(&app, &state, true).await;
    Ok(())
}

/// 软件内一体模式起播过渡幕点击右上角 ✕ 取消起播：中止交接、彻底关闭 mpv 进程并撤幕。
#[tauri::command]
pub async fn mpv_integrated_cancel(app: AppHandle, state: State<'_, AppState>) -> Result<(), String> {
    mpv_integrated::abort_enter(&app, None, "user-cancel");
    if let Some(m) = state.mpv.lock().await.take() {
        tauri::async_runtime::spawn(async move {
            m.shutdown().await;
        });
    }
    Ok(())
}

#[tauri::command]
pub async fn mpv_toggle_pause(state: State<'_, AppState>) -> Result<(), String> {
    let slot = state.mpv.lock().await;
    if let Some(m) = slot.as_ref() {
        m.command(json!(["cycle", "pause"])).await?;
    }
    Ok(())
}

/// [lc-093] App 形态（内嵌小窗 / 全页全屏）→ mpv 的 `fullscreen` 属性镜像。
/// uosc 用它当底栏双形态判据（小窗只留 播放暂停+上下一集 | 时间 | 全屏；全屏保持原样）。
#[tauri::command]
pub async fn mpv_set_ui_fullscreen(state: State<'_, AppState>, on: bool) -> Result<(), String> {
    let slot = state.mpv.lock().await;
    if let Some(m) = slot.as_ref() {
        m.set_ui_fullscreen(on).await?;
    }
    Ok(())
}

#[tauri::command]
pub async fn mpv_seek(state: State<'_, AppState>, seconds: f64, absolute: bool) -> Result<(), String> {
    let slot = state.mpv.lock().await;
    if let Some(m) = slot.as_ref() {
        let mode = if absolute { "absolute" } else { "relative" };
        m.command(json!(["seek", seconds, mode])).await?;
    }
    Ok(())
}

/// [lc-085] 输入转发：视频是原生子窗（浮在 WebView 之上）且 libmpv 内嵌模式下 mpv 不自行
/// 接收鼠标/键盘（它建的嵌入子窗是 disabled 的）——鼠标事件由页面代收后经此命令转成 mpv 的
/// `mouse` / `keypress` 命令。uosc 底栏出现、左键暂停、右键菜单、滚轮音量、双击全屏全靠这条通道。
/// 坐标语义：相对视频窗客户区的**设备像素**（前端已按 dpr 换算）。
/// 按钮编码同 mpv：0=左 1=中 2=右；负数=释放（-1 左 / -2 中 / -3 右）；滚轮 3=上 4=下。
#[tauri::command]
pub async fn mpv_input(
    state: State<'_, AppState>,
    kind: String,
    x: f64,
    y: f64,
    button: Option<i64>,
    key: Option<String>,
) -> Result<(), String> {
    let slot = state.mpv.lock().await;
    if let Some(m) = slot.as_ref() {
        let cmd = match kind.as_str() {
            "move" => json!(["mouse", x as i64, y as i64]),
            "button" | "wheel" => json!(["mouse", x as i64, y as i64, button.unwrap_or(0)]),
            "key" => json!(["keypress", key.unwrap_or_default()]),
            _ => return Ok(()),
        };
        if kind != "move" {
            libmpv::trace(&format!("input {} -> {:?}", kind, cmd)); // 低频事件留痕（move 太频繁不记）
        }
        // 鼠标位置偶发越界等返回非 success，属正常，不向页面冒错
        let _ = m.command(cmd).await;
    }
    Ok(())
}

#[tauri::command]
pub async fn mpv_set_volume(state: State<'_, AppState>, volume: f64) -> Result<(), String> {
    let slot = state.mpv.lock().await;
    if let Some(m) = slot.as_ref() {
        m.command(json!(["set_property", "volume", volume])).await?;
    }
    Ok(())
}

#[tauri::command]
pub async fn mpv_set_rate(state: State<'_, AppState>, rate: f64) -> Result<(), String> {
    let slot = state.mpv.lock().await;
    if let Some(m) = slot.as_ref() {
        m.command(json!(["set_property", "speed", rate])).await?;
    }
    Ok(())
}

/// [playlist] 下一集 / 上一集：直接操作 mpv 播放列表（uosc 底栏的「上一集/下一集」按钮
/// 走的就是 input.conf 里的 `playlist-prev`/`playlist-next`；这两个命令供手柄/页面调用）。
/// 单集场景下 mpv 的 playlist-next/prev 会返回 success 但不动作，属预期。
#[tauri::command]
pub async fn mpv_next_episode(state: State<'_, AppState>) -> Result<(), String> {
    let slot = state.mpv.lock().await;
    if let Some(m) = slot.as_ref() {
        m.command(json!(["playlist-next"])).await?;
    }
    Ok(())
}

#[tauri::command]
pub async fn mpv_prev_episode(state: State<'_, AppState>) -> Result<(), String> {
    let slot = state.mpv.lock().await;
    if let Some(m) = slot.as_ref() {
        m.command(json!(["playlist-prev"])).await?;
    }
    Ok(())
}

/// [playlist] 当前播放列表位置：`{ pos, count }`（pos 从 0 开始，-1 = 空闲）。
/// 前端/手柄可用于显示「第 N/M 集」或做边界判断。
#[tauri::command]
pub async fn mpv_playlist_info(state: State<'_, AppState>) -> Result<Value, String> {
    let slot = state.mpv.lock().await;
    let Some(m) = slot.as_ref() else {
        return Ok(json!({ "pos": -1, "count": 0 }));
    };
    let pos = m
        .command(json!(["get_property", "playlist-pos"]))
        .await
        .ok()
        .and_then(|v| v.get("data").and_then(|d| d.as_i64()))
        .unwrap_or(-1);
    let count = m
        .command(json!(["get_property", "playlist-count"]))
        .await
        .ok()
        .and_then(|v| v.get("data").and_then(|d| d.as_i64()))
        .unwrap_or(0);
    Ok(json!({ "pos": pos, "count": count }))
}

