//! 播放地址解析、直播流提取、整季/目录 M3U 播单组装与片头片尾跳过元数据推送。

use crate::commands::auth::relogin;
use crate::commands::media::DETAIL_LIST_TTL_SECS;
use crate::{
    config::Config, danmaku_shim, disk_cache, fnapi, history, libmpv, proxy, zh, AppState,
};
use serde_json::{json, Value};
use tauri::AppHandle;

/// [lc-1615] 播放解析结果。原先是 `(guid, type, title)` 三元组；观影记录要在「成功起播」
/// 那一刻落盘海报/锚点 id/季集号等元数据，而 play/info 的响应本就包含它们 —— 就地扩展，
/// 免得起播后再补一次网络请求。
pub(super) struct PlayResolution {
    /// 拉流用 guid（Episode/Movie）
    pub(super) play_guid: String,
    /// [progress] 该条目的媒体/流 guid（play/info 顶层字段）——回传飞牛 `play/record` 必需。
    pub(super) media_guid: String,
    pub(super) video_guid: String,
    pub(super) audio_guid: String,
    pub(super) subtitle_guid: String,
    /// 类型（Movie / Episode / ...）
    pub(super) kind: String,
    /// 展示标题（`剧名 - SxxEyy: 集名` 形态，供 mpv force-media-title）
    pub(super) media_title: String,
    /// 剧名（电影为空）
    pub(super) tv_title: String,
    /// 集名（item.title；电影 = 片名）
    pub(super) ep_title: String,
    /// 海报（NAS 相对路径；可能为空）
    pub(super) poster: String,
    /// trim_id 锚点解析出的 TMDB / Bangumi id（可能为空）
    pub(super) tmdb_id: String,
    pub(super) bgm_id: String,
    /// 季号 / 集号（0 = 无）
    pub(super) season: i64,
    pub(super) episode: i64,
    /// 所属季 guid（剧集 = play/info 的 parent_guid；电影为空）
    pub(super) parent_guid: String,
    /// [speed] 剧级 guid（跨季也同一部剧）
    pub(super) series_guid: String,
    /// [lc-1631] 条目总时长（ms；0 = 未知）
    pub(super) duration_ms: u64,
    /// [lc-2365] 服务端续播点（`play/info` 顶层 `ts`，秒；0 = 无进度）
    pub(super) pos_secs: f64,
    /// [live] 电视直播直链（`play/info.live_channels[].path`）
    pub(super) live_url: Option<String>,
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
pub(super) async fn resolve_play_guid(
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
pub(super) async fn season_episode_values(cfg: &Config, season_guid: &str) -> Result<Vec<Value>, String> {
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
pub(super) async fn video_folder_values(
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
pub(super) async fn push_skip_metadata(state: &AppState, payload: Value) {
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
