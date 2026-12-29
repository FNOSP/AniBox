//! TMDB Tauri 命令层与跨模块迷你元数据/播映排期查询。

use super::client::*;
use super::normalize::*;
use crate::disk_cache;
use crate::mirror_sign;
use serde_json::{json, Value};

#[tauri::command]
pub async fn tmdb_show_details(arg: Value) -> Result<Value, String> {
    let mt = if arg.get("mediaType").and_then(|v| v.as_str()) == Some("movie") {
        "movie"
    } else {
        "tv"
    };
    let title = arg.get("title").and_then(|v| v.as_str()).unwrap_or("").to_string();
    let year = arg.get("year").and_then(|v| v.as_str()).unwrap_or("").to_string();
    // [lc-2286] force：顶栏 ⟳ 传入时跳过落盘缓存强制回源（演员头像修复后需要刷新数据面）
    let force = arg.get("force").and_then(|v| v.as_bool()).unwrap_or(false);

    // 1) 定位条目：**trim_id/tmdbId/imdbId 精确锚优先**，锚不到才标题搜索（带相似度门槛）
    let Resolved { id, matched_by } = resolve_tmdb_id(&arg, mt, &title, &year).await?;
    crate::libmpv::trace(&format!("[tmdb] show_details mt={mt} title=「{title}」 → {id} ({matched_by}) force={force}"));

    // 2) 详情 + append_to_response（对齐主仓库字段清单；语言/图片/视频参数全在 detail_path 里显式带）
    let append = if mt == "tv" {
        "aggregate_credits,credits,external_ids,keywords,content_ratings,alternative_titles,images,videos,watch/providers,recommendations"
    } else {
        "credits,external_ids,keywords,alternative_titles,images,videos,release_dates,watch/providers,recommendations"
    };
    // [lc-1417] **落盘缓存 30 天**：键按 mt + tmdb id，同一部剧任何入口进来都命中同一份。
    //   缓存的是**上游原始响应**（不是归一化结果）—— 归一化逻辑改了不必等缓存过期。
    //   v2：include_image_language 补齐 zh/ja/ko 后升级缓存键，避免命中旧的 logos:[] 缓存。
    let detail_key = format!("json:show:v2:{mt}:{id}");
    let d = if force {
        crate::libmpv::trace(&format!("[tmdb] show_details force=true 跳过缓存 {detail_key}"));
        let fresh = get_json(&detail_path(mt, id, append)).await?;
        disk_cache::json_put(&detail_key, &fresh);
        fresh
    } else if let Some(v) = disk_cache::json_get(&detail_key, SHOW_TTL_SECS) {
        crate::libmpv::trace(&format!("[tmdb] show_details 命中缓存 {detail_key}"));
        v
    } else {
        let fresh = get_json(&detail_path(mt, id, append)).await?;
        disk_cache::json_put(&detail_key, &fresh);
        fresh
    };

    // 3) 归一化（字段与主仓库 normalizeShow 对齐，只取渲染需要的）
    let s = |k: &str| d.get(k).and_then(|v| v.as_str()).unwrap_or("").to_string();
    // 演员表：TMDB 主源（剧集 aggregate_credits 带"演了几集"）。前端另有 tmdb_credits（落盘缓存）优先用，
    // 这里保留一份是为了 credits 命令失败时仍有兜底数据（同一次 append，零额外请求）。
    let (cast, crew) = normalize_credits(&d);

    // 默认横图与竖版海报：严格取 TMDB 首张图片（顶层主图优先，缺失则取 images 列表首张），
    // 确保首页轮播、详情页与艺术图列表首张完全一致，不再因面积并列取到末尾冷门图。
    let hero_backdrop = pick_hero_path(&d, "backdrops", "backdrop_path");
    let hero_poster = pick_hero_path(&d, "posters", "poster_path");

    // 艺术图候选池与剧照列表：以默认首图置顶，保留 TMDB 原始顺序去重（不再剔除 backdrop_path）。
    let backdrops: Vec<String> = build_image_pool(&d, "backdrops", &hero_backdrop, Some(400));

    // [lc-2247] 作品标题 logo（电影详情页「杂志风」版式用）：从 images.logos 里挑**两张**——
    //   · 中文优先（观众看得懂），同语种取面积最大；
    //   · 另外保留一张英文/其它语言的，供「中文版是白字、当前是浅色主题」时兜底。
    //   实测该片的 zh logo 是白色字（430×71），直接放浅底上等于隐形，所以两种都要给前端。
    //   排序口径：中文优先 → 面积大优先 → vote_average 高优先。
    //   [lc-2385] 抽成独立函数 `pick_title_logos` 便于单测（原来内联在详情流程里，
    //   挑错了只能靠真机看；而"没 logo 就空白"正是用户报的那个问题的同类）。
    let (title_logo, title_logo_alt) = pick_title_logos(&d);

    // [lc-2247] 地区 / 语言（纯展示）：origin_country 取首个国家代码，original_language 原样给。
    let origin_country = d
        .pointer("/origin_country/0")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_string();
    let original_language = d
        .get("original_language")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_string();

    // [lc-1655] 4K 剧照（电影详情页全屏轮播用）：只留 `width >= 3840` 的原图，**不排除 hero 主图**
    //   （只剩 1 张 4K 时轮播也有内容），按面积降序（大图在前）取前 6 张，只输出 file_path。
    //   与上面的 `backdrops` 字段互不影响（那是有序列表，剧集页等其它消费者仍在用）。
    let mut stills4k_ranked: Vec<(i64, String)> = d
        .pointer("/images/backdrops")
        .and_then(|b| b.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|b| {
                    let p = b
                        .get("file_path")
                        .and_then(|v| v.as_str())
                        .filter(|p| !p.is_empty())?;
                    let w = b.get("width").and_then(|v| v.as_i64()).unwrap_or(0);
                    if w < 3840 {
                        return None;
                    }
                    let h = b.get("height").and_then(|v| v.as_i64()).unwrap_or(0);
                    Some((w * h, p.to_string()))
                })
                .collect()
        })
        .unwrap_or_default();
    stills4k_ranked.sort_by(|a, b| b.0.cmp(&a.0));
    let stills4k: Vec<String> = stills4k_ranked
        .into_iter()
        .take(6)
        .map(|(_, p)| p)
        .collect();

    // [lc-2417] 「图片偏好」候选池：艺术图 / 海报 / Logo 三套**全量** file_path。
    //   海报与剧照均以 TMDB 默认首图置顶，其余按 TMDB 原序去重保留，
    //   确保「默认」与列表第 1 张严格一致。
    let poster_pool: Vec<Value> = build_image_pool(&d, "posters", &hero_poster, None)
        .into_iter()
        .map(Value::String)
        .collect();
    // Logo 需要语种：按与 pick_title_logos 一致的口径（横版优先 → zh 优先 → 面积降序），输出 {path, lang}
    let mut logo_ranked: Vec<(u8, bool, i64, String, String)> = d
        .pointer("/images/logos")
        .and_then(|v| v.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|it| {
                    let p = it
                        .get("file_path")
                        .and_then(|v| v.as_str())
                        .filter(|p| !p.is_empty())?;
                    let orient = logo_orientation_rank(it);
                    let w = it.get("width").and_then(|v| v.as_i64()).unwrap_or(0);
                    let h = it.get("height").and_then(|v| v.as_i64()).unwrap_or(0);
                    let lang = it
                        .get("iso_639_1")
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .to_string();
                    Some((orient, lang == "zh", w * h, p.to_string(), lang))
                })
                .collect()
        })
        .unwrap_or_default();
    logo_ranked.sort_by(|a, b| b.0.cmp(&a.0).then(b.1.cmp(&a.1)).then(b.2.cmp(&a.2)));
    let logo_pool: Vec<Value> = logo_ranked
        .into_iter()
        .map(|(_, _, _, path, lang)| serde_json::json!({ "path": path, "lang": lang }))
        .collect();
    /* [lc-2417] ⚠ 必须在 `json!` 宏**外面**把三个池装成一个 serde_json::Value：
      下方那个 `Ok(json!({...}))` 是几十个字段的巨型字面量，直接把 Vec 塞进去会触发
      宏的递归上限（`recursion limit reached while expanding json_internal!`，实测踩到）。
       用 map! 预组装后，宏里只嵌一个标识符，展开深度立刻降下来。 */
    let mut image_pools = serde_json::Map::new();
    image_pools.insert("artPool".to_string(), Value::Array(backdrops.iter().cloned().map(Value::String).collect()));
    image_pools.insert("posterPool".to_string(), Value::Array(poster_pool));
    image_pools.insert("logoPool".to_string(), Value::Array(logo_pool));

    // 相似剧集（recommendations）
    let recommendations: Vec<Value> = d
        .pointer("/recommendations/results")
        .and_then(|r| r.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|r| {
                    let tmdb_id = r.get("id")?.as_i64()?;
                    let t = if mt == "movie" {
                        r.get("title").or_else(|| r.get("original_title"))
                    } else {
                        r.get("name").or_else(|| r.get("original_name"))
                    }
                    .and_then(|v| v.as_str())?
                    .to_string();
                    let date = if mt == "movie" {
                        r.get("release_date")
                    } else {
                        r.get("first_air_date")
                    }
                    .and_then(|v| v.as_str())
                    .unwrap_or("");
                    // [lc-1658] 补足卡片展示所需的图片与评分字段：
                    //   poster/backdrop 取 TMDB 的 *_path（空串兜底），rating 为 vote_average。
                    //   前端「关联」标签在 BGM 无关联时用这些字段回退渲染 TMDB 推荐卡片。
                    let poster = r
                        .get("poster_path")
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .to_string();
                    let backdrop = r
                        .get("backdrop_path")
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .to_string();
                    let rating = r
                        .get("vote_average")
                        .and_then(|v| v.as_f64())
                        .unwrap_or(0.0);
                    Some(json!({
                        "tmdbId": tmdb_id,
                        "title": t,
                        "year": year_of(date),
                        "poster": poster,
                        "backdrop": backdrop,
                        "rating": rating,
                    }))
                })
                .collect::<Vec<_>>()
        })
        .unwrap_or_default();
    let recommendations: Vec<Value> =
        recommendations.into_iter().take(8).collect();

    // 别名（tv: results / movie: titles）
    let alt = if mt == "tv" {
        d.pointer("/alternative_titles/results")
    } else {
        d.pointer("/alternative_titles/titles")
    };
    let title_v = s("name");
    let title_v = if title_v.is_empty() { s("title") } else { title_v };
    let original = if mt == "movie" {
        s("original_title")
    } else {
        s("original_name")
    };
    let aliases: Vec<String> = alt
        .and_then(|a| a.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|x| x.get("title").and_then(|t| t.as_str()))
                .filter(|t| !t.is_empty() && t != &title_v && t != &original)
                .take(8)
                .map(|t| t.to_string())
                .collect()
        })
        .unwrap_or_default();

    // 关键词
    let kw = if mt == "tv" {
        d.pointer("/keywords/results")
    } else {
        d.pointer("/keywords/keywords")
    };
    let keywords = names_of(kw).into_iter().take(16).collect::<Vec<_>>();

    // 在线看 / 分级：**按地区并列**（不再合并成一锅、也不给 CN 任何特判——没数据的地区直接不出现）
    let providers_by_region = providers_by_region(&d);
    let ratings_by_region = ratings_by_region(&d, mt);
    let videos = videos_of(&d);

    let air = if mt == "movie" { s("release_date") } else { s("first_air_date") };

    Ok(json!({
        "tmdbId": id,
        "matchedBy": matched_by,
        "mediaType": mt,
        "title": title_v,
        "originalTitle": original,
        "overview": s("overview"),
        // [lc-2259] 宣传语（电影常有、剧集多为空）：杂志风详情页标题区展示用。
        "tagline": s("tagline"),
        "year": year_of(&air),
        "airDate": air,
        "status": s("status"),
        "seasons": d.get("number_of_seasons").and_then(|v| v.as_i64()).unwrap_or(0),
        "episodes": d.get("number_of_episodes").and_then(|v| v.as_i64()).unwrap_or(0),
        // [lc-2390] 已播出集数（整部剧累计，不含未播）：首页 hero 标签「更新至 N 集」用。
        //   0 = 未开播/拿不到 last_episode_to_air，前端据此不显示集数标签。
        "airedEpisodes": if mt == "tv" { aired_episodes(&d) } else { 0 },
        "rating": d.get("vote_average").and_then(|v| v.as_f64()).unwrap_or(0.0),
        "votes": d.get("vote_count").and_then(|v| v.as_i64()).unwrap_or(0),
        "popularity": d.get("popularity").and_then(|v| v.as_f64()).unwrap_or(0.0),
        "genres": names_of(d.get("genres")),
        "networks": names_of(d.get("networks")),
        "cast": cast,
        "crew": crew,
        // 剧照排序：vote_average 降序（主仓库 normalizeShow 同款）
        "backdrops": backdrops,
        // [lc-1433] 高清横图（面积最大的那张；轮播 hero 主用）——前端拼 `t/p/original{path}`，
        //   走 fntvimg 代理**拉了即落盘**；空串 = TMDB 没图，前端回退飞牛自带图。
        "heroBackdrop": hero_backdrop,
        // [lc-1433] 高清竖版海报（面积最大；详情页封面主用），同样拼 `t/p/original`。
        "heroPoster": hero_poster,
        // [lc-1655] 4K 剧照（电影全屏轮播用）：`width >= 3840` 且按面积降序，最多 6 条 file_path。
        "stills4k": stills4k,
        // [lc-2247] 作品标题 logo（file_path）：primary = 中文优先那张；
        //   titleLogoAlt = 另一语种那张（中文版常是白字，浅色主题下用 alt 兜底）。
        "titleLogo": title_logo,
        "titleLogoAlt": title_logo_alt,
        // [lc-2417] 「图片偏好」候选池（全量 file_path，面积降序）。
        //   artPool = images.backdrops（艺术图/剧照同源，详情页背景也是这套）；
        //   posterPool = images.posters；
        //   logoPool = images.logos，元素是 {path, lang}（zh 优先排序，lang 供前端标记）。
        //   与上面的 heroBackdrop/heroPoster/titleLogo 并存：那几个是"默认挑好的最佳值"，
        //   这几个是"给用户挑的候选集"，语义不同，不要合并。
        //   ⚠ 值在宏外预组装（见 image_pools 注释）：直接内联会撞 json! 的递归上限。
        "imagePools": Value::Object(image_pools),
        // [lc-2247] 地区与语言（原始代码，如 "JP" / "ja"），前端映射成中文展示。
        "originCountry": origin_country,
        "originalLanguage": original_language,
        "keywords": keywords,
        "aliases": aliases,
        // 预告片（include_video_language=zh-CN,en,ja,null 才拿得到）
        "videos": videos,
        // 按地区并列的在线观看与分级（前端逐地区渲染并标地区名）
        "providersByRegion": providers_by_region,
        "ratingsByRegion": ratings_by_region,
        "recommendations": recommendations,
        "externalIds": {
            "imdb": d.pointer("/external_ids/imdb_id").and_then(|v| v.as_str())
                .or_else(|| d.get("imdb_id").and_then(|v| v.as_str())).unwrap_or(""),
            "tmdb": id.to_string(),
            "wikidata": d.pointer("/external_ids/wikidata_id").and_then(|v| v.as_str()).unwrap_or(""),
            "instagram": d.pointer("/external_ids/instagram_id").and_then(|v| v.as_str()).unwrap_or(""),
            "twitter": d.pointer("/external_ids/twitter_id").and_then(|v| v.as_str()).unwrap_or(""),
        },
    }))
}

/// 演员表（**TMDB 主源**，前端详情页「演职人员」用它）：精确锚点（trim_id tm*/tt*、tmdbId、imdbId）
/// 优先 → 标题搜索（相似度门槛）兜底；结果按 `cacheKey`（fnOS 条目 guid）与 `tmdb id` **两层落盘缓存**，
/// 7 天 TTL —— 命中本地就**绝不重复请求**（用户明确要求"拉了就本地缓存不要多拉"）。
///
/// arg:
///   title/year/mediaType —— 搜索兜底与展示用
///   trimId/tmdbId/imdbId —— 精确锚点（能定位就不搜索）
///   seasonNumber        —— [季级演员] 剧集传入当前季号（>0）时改取 `/season/{n}/credits` 的本季 cast；
///                          缺省/0 仍取剧级 aggregate credits（含 crew）
///   cacheKey            —— fnOS 条目 guid（同一部剧不同季/集共用一条缓存时传同一个键）
/// 返回 { tmdbId, mediaType, matchedBy, cast[], crew[] }（字段形状见 normalize_credits）。
#[tauri::command]
pub async fn tmdb_credits(arg: Value) -> Result<Value, String> {
    let mt = if arg.get("mediaType").and_then(|v| v.as_str()) == Some("movie") {
        "movie"
    } else {
        "tv"
    };
    let title = arg.get("title").and_then(|v| v.as_str()).unwrap_or("").trim().to_string();
    let year = arg.get("year").and_then(|v| v.as_str()).unwrap_or("").to_string();
    let cache_key = arg
        .get("cacheKey")
        .and_then(|v| v.as_str())
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty());
    // [季级演员] seasonNumber > 0 且为剧集时，演员表按「该季 credits」取（TMDB 季端点只给 cast）；
    //   制作人员仍回落到剧级 aggregate credits（季端点没有 crew）。
    let season = if mt == "tv" {
        arg.get("seasonNumber")
            .and_then(|v| v.as_i64().or_else(|| v.as_str().and_then(|s| s.trim().parse().ok())))
            .filter(|n| *n > 0)
    } else {
        None
    };

    // [lc-2286] force：顶栏 ⟳ 传入时跳过两级缓存强制回源（演员头像等 TMDB 数据面刷新用）
    let force = arg.get("force").and_then(|v| v.as_bool()).unwrap_or(false);
    // ① 条目级缓存（guid → 结果）：命中就完全不发请求，连"定位"都省了。
    //   季级请求的 guid 由前端传「季 guid」，且再拼上 `:s{n}` 双保险，避免与剧级缓存串味。
    let guid_key = cache_key.as_ref().map(|k| match season {
        Some(n) => format!("json:credits:guid:{k}:s{n}"),
        None => format!("json:credits:guid:{k}"),
    });
    if let Some(k) = &guid_key {
        if !force {
            if let Some(v) = disk_cache::json_get(k, CREDITS_TTL_SECS) {
                crate::libmpv::trace(&format!("[tmdb] credits 缓存命中（guid {k}）"));
                return Ok(v);
            }
        }
    }

    // ② 定位 TMDB id（精确锚优先）
    let Resolved { id, matched_by } = resolve_tmdb_id(&arg, mt, &title, &year).await?;
    let data_key = match season {
        Some(n) => format!("json:credits:{mt}:{id}:s{n}"),
        None => format!("json:credits:{mt}:{id}"),
    };

    // ③ 条目共享缓存（tmdb id → 演员表）：同一部剧的季/集条目共用
    let payload = if !force {
        if let Some(mut v) = disk_cache::json_get(&data_key, CREDITS_TTL_SECS) {
            crate::libmpv::trace(&format!("[tmdb] credits 命中 id 缓存 {data_key}"));
            // 缓存体里的 matchedBy 是"当时怎么定位到的"；本次定位方式可能不同（guid 已变/trim 新增）
            if let Some(o) = v.as_object_mut() {
                o.insert("matchedBy".into(), json!(matched_by));
                o.insert("cached".into(), json!(true));
            }
            v
        } else {
            match season {
                Some(n) => {
                    // 季级：只取 cast（本季登场演员）；crew 留空 → 前端回落剧级 showCrew。
                    let d = get_json(&season_credits_path(id, n)).await?;
                    let (cast, _crew) = normalize_credits(&d);
                    let v = json!({
                        "tmdbId": id,
                        "mediaType": mt,
                        "seasonNumber": n,
                        "matchedBy": matched_by,
                        "cached": false,
                        "cast": cast,
                        "crew": [],
                    });
                    disk_cache::json_put(&data_key, &v);
                    v
                }
                None => {
                    let d = get_json(&credits_path(mt, id)).await?;
                    let (cast, crew) = normalize_credits(&d);
                    let v = json!({
                        "tmdbId": id,
                        "mediaType": mt,
                        "matchedBy": matched_by,
                        "cached": false,
                        "cast": cast,
                        "crew": crew,
                    });
                    disk_cache::json_put(&data_key, &v);
                    v
                }
            }
        }
    } else {
        // [lc-2286] force：强制回源（仍写回两级缓存，后续非 force 命中新数据）
        match season {
            Some(n) => {
                let d = get_json(&season_credits_path(id, n)).await?;
                let (cast, _crew) = normalize_credits(&d);
                let v = json!({
                    "tmdbId": id,
                    "mediaType": mt,
                    "seasonNumber": n,
                    "matchedBy": matched_by,
                    "cached": false,
                    "cast": cast,
                    "crew": [],
                });
                disk_cache::json_put(&data_key, &v);
                if let Some(k) = &guid_key {
                    disk_cache::json_put(k, &v);
                }
                v
            }
            None => {
                let d = get_json(&credits_path(mt, id)).await?;
                let (cast, crew) = normalize_credits(&d);
                let v = json!({
                    "tmdbId": id,
                    "mediaType": mt,
                    "matchedBy": matched_by,
                    "cached": false,
                    "cast": cast,
                    "crew": crew,
                });
                disk_cache::json_put(&data_key, &v);
                if let Some(k) = &guid_key {
                    disk_cache::json_put(k, &v);
                }
                v
            }
        }
    };

    if let Some(k) = &guid_key {
        disk_cache::json_put(k, &payload);
    }
    crate::libmpv::trace(&format!(
        "[tmdb] credits mt={mt} id={id} 演职员 {} 条 ({matched_by})",
        payload.get("cast").and_then(|v| v.as_array()).map(|a| a.len()).unwrap_or(0)
    ));
    Ok(payload)
}

/// [lc-1576] 评分分布（详情页「评分透视」柱状图）：**BGM 没有 rating.count 时由前端改用它兜底**。
/// 走镜像**新增的签名路由** `GET /rating-details/{movie|tv}/{id}`（上游官方 API 没有这条路径；
/// 与 /3/* 同套准入签名——签名的 path 取自解析后的 URL，与实际请求逐字节一致，见 mirror_get_full）。
/// 返回**原样透传**：`{"histogram":[{"key":1,"count":89},...]}`（1~10 分分布；转 {"1":..,"10":..}
/// 与裁无效项都由前端做）。落盘缓存 24h（参考 tmdb_credits 的写法）：分布一天最多动一两次，
/// 详情页来回切换/重进不该重复打镜像。
#[tauri::command]
pub async fn tmdb_rating_details(id: i64, media_type: String) -> Result<Value, String> {
    let mt = match media_type.trim() {
        "movie" => "movie",
        "tv" => "tv",
        other => return Err(format!("media_type 只支持 movie/tv：{other}")),
    };
    if id <= 0 {
        return Err(format!("id 非法：{id}"));
    }
    let key = format!("json:rating:{mt}:{id}");
    if let Some(v) = disk_cache::json_get(&key, RATING_TTL_SECS) {
        crate::libmpv::trace(&format!("[tmdb] rating_details 命中缓存 {key}"));
        return Ok(v);
    }
    let v = get_json_mirror_only(&format!("/rating-details/{mt}/{id}")).await?;
    disk_cache::json_put(&key, &v);
    crate::libmpv::trace(&format!("[tmdb] rating_details {mt}/{id} 已拉取并落盘 {key}"));
    Ok(v)
}

/// [lc-123] 发现页左栏取数：`/3/discover/{tv|movie}` 一条命令带三种口味（**参数**决定，不做三条命令：
/// 三者只差 query，拆开只会把"vote_count 例外"这类边界抄三遍）。
///   arg.mode      : "season"（默认）= 当季热门网格；"upcoming" = 即将播出；
///                   [lc-1577] "popular" = 全时段热门榜（不带日期窗口）；
///                   [lc-1600] "trending" = TMDB 周热门（游客模式首页用；走 `/3/trending/{tv|movie}/week`，
///                            响应与 discover 同形，同样复用 discover_payload）
///                   [lc-1604] "anime" = 游客首页「最近热门番剧」（动画题材16 + 日本原作语言 + 近半年窗口，见 anime_path）
///   arg.mediaType : "tv"（默认）| "movie"（决定 discover 路径与日期字段名）
///   arg.season    : "current"（默认）| "next"（只对 mode=season 有意义）
///   arg.page      : 1..25（默认 1，夹紧；镜像/上游都有缓存，翻页成本低）
///                   [lc-123-rev] 3 → 25：「即将播出」的「加载更多」要能翻到几百条
///                   （20 条/页 × 25 = 500；上游 total_pages 由前端再夹一次）
/// 参数取值（**全部经真机实测**，见 tests::live_* 与报告）：
///   当季：sort_by=popularity.desc + first_air_date.gte/lte=<当季首末> + vote_count.gte=5
///         （5 是"滤掉刚建条目/零票垃圾"的下限；取 10 会把季初的网格削到十几条）
///   即将：sort_by=popularity.desc + first_air_date.gte=<今天> —— **绝不能带 vote_count.gte**：
///         未开播条目 vote_count=0，同一过滤器会把整个列表滤空（实测 total_results=0）。
///   [lc-1577] 热门：sort_by=popularity.desc + vote_count.gte=100（无日期窗口；见 popular_path）
///   [lc-1600] 趋势：trending 端点自带排序（周榜），**不带任何 discover 过滤参数**（见 trending_path）
/// language **由客户端显式带上**（`discover_path` 里统一拼 `language=zh-CN`）——镜像已不再注入，
/// 依赖镜像默认值会在换端点/换 worker 版本时静默退回英文标题。
/// 每条 item 返回 `poster` 与 **`backdropPath`**（16:9 横图，前端主推卡/横向卡优先用它）。
/// [lc-123-rev5] 落盘缓存 + 条件请求（TTL 见 DISCOVER_TTL_*）：
///   arg.force  : true = **跳过本地 TTL 检查**去探测（手动刷新用；**仍然带 If-None-Match**）
///   arg.noEtag : true = 连条件头都不带（**失败重试**用：强制全量重拉）
///   返回里带 `changed`：false = 缓存命中或 304（**内容与上次一致，前端不许碰 UI**）。
#[tauri::command]
pub async fn tmdb_discover(arg: Value) -> Result<Value, String> {
    let is_movie = arg.get("mediaType").and_then(|v| v.as_str()) == Some("movie");
    // [lc-1577] 四种口味：当季（默认）/ 即将播出 / 热门（全时段）/ [lc-1600] 趋势（周榜）
    // [lc-1604] 第五种：anime（游客首页「热门番剧」，动画题材+日本原作语言，见 anime_path）
    let mode = match arg.get("mode").and_then(|v| v.as_str()) {
        Some("upcoming") => "upcoming",
        Some("popular") => "popular",
        Some("trending") => "trending",
        Some("anime") => "anime",
        _ => "season",
    };
    let next = arg.get("season").and_then(|v| v.as_str()) == Some("next");
    let page = arg.get("page").and_then(|v| v.as_i64()).unwrap_or(1).clamp(1, 25); // [lc-123-rev] 3→25：见上方 arg.page 注释
    let force = arg.get("force").and_then(|v| v.as_bool()).unwrap_or(false);
    let no_etag = arg.get("noEtag").and_then(|v| v.as_bool()).unwrap_or(false);
    let media_type = if is_movie { "movie" } else { "tv" };
    // tv 的日期字段是 first_air_date，电影是 primary_release_date —— 同一条路径按类型换名
    let (gte_key, lte_key) = if is_movie {
        ("primary_release_date.gte", "primary_release_date.lte")
    } else {
        ("first_air_date.gte", "first_air_date.lte")
    };
    let today = today_ymd();
    let (gte, lte) = if mode == "upcoming" {
        (today.clone(), String::new())
    } else if mode == "popular" {
        // 热门：全时段 —— 不带日期窗口（空 gte/lte 只进缓存键与 payload 元信息）
        (String::new(), String::new())
    } else if mode == "trending" {
        // [lc-1600] 趋势（周榜）：端点自带排序/窗口，同样不带 discover 过滤参数
        (String::new(), String::new())
    } else if mode == "anime" {
        // [lc-1604] 最近热门番剧：**近半年滚动窗口**（今天 - 180 天，无 lte）——
        // 无窗口会退化成"全站最热动画"（哆啦A梦/死神 这类常青老番霸榜），与"最近热门"语义不符。
        // 日期分解就地完成（同当季分支的写法），只产出 gte；gte 进缓存键 → 跨天自然分格。
        let days = (mirror_sign::now_secs() / 86_400) as i64 - 180;
        let (y, m, d) = civil_from_days(days);
        (format!("{y:04}-{m:02}-{d:02}"), String::new())
    } else {
        // 当季/下季：由**今天**推季度首末（日期分解就地完成，不做"字符串→元组"的双表示）
        let (ty, tm, _) = civil_from_days((mirror_sign::now_secs() / 86_400) as i64);
        quarter_bounds(ty, tm, next)
    };

    // 路径统一由 discover_path / popular_path / trending_path / anime_path 拼（含显式 language=zh-CN 与 vote_count 例外）
    let path = if mode == "popular" {
        popular_path(media_type, page)
    } else if mode == "trending" {
        trending_path(media_type)
    } else if mode == "anime" {
        anime_path(&gte, page)
    } else {
        discover_path(media_type, gte_key, &gte, lte_key, &lte, mode == "season", page)
    };

    // [lc-123-rev5] 「先读缓存 → 判断 TTL → 过期才打网络」的唯一入口：
    //   · 缓存新鲜且非 force → 命中即返回（**零网络**）； · 过期/force → 带 ETag 条件请求（304 就不动内容）。
    let season_key = match mode {
        "upcoming" => "upcoming",
        "popular" => "popular",
        // [lc-1600] 趋势周榜：缓存键独立成格（45 分钟 TTL，与当季/热门互不挤占）
        "trending" => "trending",
        // [lc-1604] 最近热门番剧：缓存键独立成格（45 分钟 TTL，与当季/热门互不挤占）
        "anime" => "anime",
        _ => {
            if next {
                "next"
            } else {
                "current"
            }
        }
    };
    // 缓存键：固定稳定量（不拼每日变动的 today/gte，由 disk_cache 严格按 3 天 TTL 控制刷新周期）
    let key_window = if mode == "season" {
        format!("{gte}|{lte}")
    } else {
        String::new()
    };
    let cache_key =
        format!("json:tmdb:discover:v2|{media_type}|{mode}|{season_key}|{page}|{key_window}");
    let ttl = if mode == "upcoming" {
        DISCOVER_TTL_UPCOMING_SECS
    } else if mode == "trending" {
        DISCOVER_TTL_TRENDING_SECS
    } else if mode == "anime" {
        // [lc-1604] 最近热门番剧：与 trending 同 TTL（45 分钟）——近半年窗口内人气排序，属滚动热度指标
        DISCOVER_TTL_TRENDING_SECS
    } else {
        DISCOVER_TTL_SEASON_SECS
    };
    let (payload, changed) = disk_cache::json_cached_conditional(
        &cache_key,
        ttl,
        force,
        no_etag,
        |_| true,
        |etag| {
            let path = path.clone();
            let today = today.clone();
            let gte = gte.clone();
            let lte = lte.clone();
            let mode = mode;
            let media_type = media_type;
            async move {
                match get_json_cond(&path, etag.as_deref()).await? {
                    MirrorGet::NotModified => Ok(disk_cache::Cond::NotModified),
                    MirrorGet::Fresh(raw, et) => Ok(disk_cache::Cond::Fresh(
                        discover_payload(&raw, is_movie, &today, mode, media_type, next, &gte, &lte, page),
                        et,
                    )),
                }
            }
        },
    )
    .await?;

    let mut out = payload;
    if let Value::Object(ref mut m) = out {
        // changed=false（缓存命中 / 304）时前端**不得**碰 UI：不加这个标志，前端只能"每次都重画"
        m.insert("changed".to_string(), json!(changed));
    }
    Ok(out)
}

/// [lc-1577] 发现页左栏「媒体库」搜索框：`/3/search/{tv|movie}?query=…`（**真实 TMDB 搜索**）。
/// 与 tmdb_discover 返回**同一套 item 形状**（含 genres），前端复用同一套三视图渲染；
/// 额外把 `query` 塞进 payload，前端据此显示「搜索结果：<关键词>（N 条）」。
/// **不做落盘缓存**：搜索是用户即时动作、结果随时间变；重复查询由镜像 45 分钟边缘缓存兜住。
#[tauri::command]
pub async fn tmdb_search(arg: Value) -> Result<Value, String> {
    let query = arg
        .get("query")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    let is_movie = arg.get("mediaType").and_then(|v| v.as_str()) == Some("movie");
    let media_type = if is_movie { "movie" } else { "tv" };
    let page = arg.get("page").and_then(|v| v.as_i64()).unwrap_or(1).clamp(1, 25);
    if query.is_empty() {
        // 空查询不请求（前端清空输入也走这条）
        return Ok(json!({
            "query": "", "mediaType": media_type, "page": 1,
            "total": 0, "totalPages": 0, "items": [],
        }));
    }
    // [lc-1778] 可选年份消歧（AI 兜底重搜传入；调用方负责「带年 0 结果退无年」重试，
    // 与 tmdb_search_best 的先精确后宽泛同思路）。前端正常搜索不传 → 行为不变。
    let year = arg
        .get("year")
        .and_then(|v| v.as_i64())
        .filter(|y| (1900..=2100).contains(y))
        .map(|y| y.to_string())
        .unwrap_or_default();
    let today = today_ymd();
    let path = format!("{}&page={page}", search_path(media_type, &query, &year));
    let raw = get_json(&path).await?;
    let mut out = discover_payload(&raw, is_movie, &today, "search", media_type, false, "", "", page);
    if let Value::Object(ref mut m) = out {
        m.insert("query".to_string(), json!(query));
    }
    Ok(out)
}

/// 演员/人物页：`GET /3/person/{id}?language=zh-CN&append_to_response=combined_credits,external_ids`。
/// **镜像优先**（get_json：镜像失败/超时/5xx/429/缺密钥 → 回退官方直连）；镜像 404（路由未提供）
/// 也允许回退直连（见 get_json_person_mirror_first）。镜像与官方同为 `/3/*` 前缀，无需改写路径。
/// 按 `json:person:{id}` 落盘缓存，TTL 与演员表一致
/// （CREDITS_TTL_SECS = 120 天）。返回归一化结构：
///   { tmdbId, name, originalName, profile, biography, birthday, deathday, placeOfBirth,
///     knownFor, works[] }
/// `works` 合并 `combined_credits.cast` + `crew`：按 (media_type, id) 去重（cast 优先保留 character，
/// crew 保留 job；同一作品两者都有时合并字段），只留 movie/tv，按 vote_count 降序、年份降序。
/// 按姓名搜索 TMDB 人物（当上游演职人员条目缺 id 时兜底解析，按名字精确命中 → popularity 降序）。

#[tauri::command]
pub async fn tmdb_person(arg: Value) -> Result<Value, String> {
    let mut id = arg
        .get("id")
        .and_then(|v| v.as_i64())
        .filter(|i| *i > 0)
        .unwrap_or(0);
    if id <= 0 {
        let name = arg
            .get("name")
            .and_then(|v| v.as_str())
            .map(|s| s.trim())
            .filter(|s| !s.is_empty())
            .ok_or_else(|| "tmdb_person 缺少合法 id 或姓名".to_string())?;
        let name_key = format!("json:person:name:{}", name.to_lowercase());
        if let Some(cached) = disk_cache::json_get(&name_key, CREDITS_TTL_SECS) {
            if let Some(cid) = cached.get("id").and_then(|v| v.as_i64()).filter(|i| *i > 0) {
                id = cid;
            }
        }
        if id <= 0 {
            let sp = format!(
                "/3/search/person?query={}&language={LANG}&page=1",
                urlencoding::encode(name)
            );
            let sr = get_json_person_mirror_first(&sp).await?;
            id = pick_search_person_id(&sr, name)
                .ok_or_else(|| format!("未在 TMDB 找到演职人员「{name}」"))?;
            disk_cache::json_put(&name_key, &json!({ "id": id, "name": name }));
        }
    }
    let key = format!("json:person:{id}");
    if let Some(v) = disk_cache::json_get(&key, CREDITS_TTL_SECS) {
        crate::libmpv::trace(&format!("[tmdb] person 命中缓存 {key}"));
        return Ok(v);
    }
    let path = format!(
        "/3/person/{id}?language={LANG}&append_to_response=combined_credits,external_ids"
    );
    // 镜像优先；镜像 404（路由未提供）时也回退官方直连（有用户 key 时），见下方封装。
    let d = get_json_person_mirror_first(&path).await?;
    let out = normalize_person(&d, id);
    disk_cache::json_put(&key, &out);
    crate::libmpv::trace(&format!(
        "[tmdb] person id={id} 已拉取并落盘 {key}（作品 {} 条）",
        out.get("works")
            .and_then(|w| w.as_array())
            .map(|a| a.len())
            .unwrap_or(0)
    ));
    Ok(out)
}

/// 单集剧照：`GET /3/tv/{tmdbId}/season/{seasonNumber}?language=zh-CN`。
/// **镜像优先**（get_json）；镜像 404（路由未提供）也允许回退官方直连（有用户 key 时），
/// 与人物接口同一封装（get_json_person_mirror_first）。
/// 按 `json:season_stills:{tmdbId}:{seasonNumber}` 落盘缓存，TTL 24 小时。返回归一化结构：
///   { tmdbId, seasonNumber, episodes: [{ episodeNumber, still, name, overview }] }
/// `still` 取 `still_path`（缺失 → 空串），`episodes` 按 episode_number 升序。
///
/// `force`（可选 bool，默认 false）：**追更场景**用。`true` 时跳过磁盘缓存读取，重新请求
/// 并覆盖缓存 —— 保证新集加入后能拿到新集的 `still_path`，而不是永远读旧缓存。
#[tauri::command]
pub async fn tmdb_season_stills(arg: Value) -> Result<Value, String> {
    let tmdb_id = arg
        .get("tmdbId")
        .and_then(|v| v.as_i64())
        .filter(|i| *i > 0)
        .ok_or_else(|| "tmdb_season_stills 缺少合法 tmdbId".to_string())?;
    let season_number = arg
        .get("seasonNumber")
        .and_then(|v| v.as_i64())
        .filter(|i| *i >= 0)
        .ok_or_else(|| "tmdb_season_stills 缺少合法 seasonNumber".to_string())?;
    let force = arg
        .get("force")
        .and_then(|v| v.as_bool())
        .unwrap_or(false);
    let key = format!("json:season_stills:{tmdb_id}:{season_number}");
    if force {
        crate::libmpv::trace(&format!("[tmdb] season_stills force=true 跳过缓存 {key}"));
    } else if let Some(v) = disk_cache::json_get(&key, SEASON_STILLS_TTL_SECS) {
        crate::libmpv::trace(&format!("[tmdb] season_stills 命中缓存 {key}"));
        return Ok(v);
    }
    let path = format!("/3/tv/{tmdb_id}/season/{season_number}?language={LANG}");
    let d = get_json_person_mirror_first(&path).await?;
    let out = normalize_season_stills(&d, tmdb_id, season_number);
    disk_cache::json_put(&key, &out);
    crate::libmpv::trace(&format!(
        "[tmdb] season_stills tv={tmdb_id} s={season_number} 已拉取并落盘 {key}（{} 集）",
        out.get("episodes")
            .and_then(|e| e.as_array())
            .map(|a| a.len())
            .unwrap_or(0)
    ));
    Ok(out)
}

/// 归一化季度剧照响应（纯函数，可单测）。
/// `episodes[].episode_number` 升序；缺字段一律降级为空串（不影响前端按集号映射）。

pub(crate) async fn mini_meta(media_type: &str, tmdb_id: i64) -> Option<Value> {
    if tmdb_id <= 0 {
        return None;
    }
    let mt = if media_type == "movie" { "movie" } else { "tv" };
    let key = format!("json:tmdb:mini:{mt}:{tmdb_id}");
    if let Some(v) = disk_cache::json_get(&key, 30 * 24 * 3600) {
        return Some(v);
    }
    let path = format!("/3/{mt}/{tmdb_id}?language={LANG}");
    let d = get_json(&path).await.ok()?;
    let s = |k: &str| d.get(k).and_then(|x| x.as_str()).unwrap_or("").to_string();
    let is_movie = mt == "movie";
    let title = if is_movie {
        let t = s("title");
        if t.is_empty() { s("original_title") } else { t }
    } else {
        let t = s("name");
        if t.is_empty() { s("original_name") } else { t }
    };
    let original = if is_movie { s("original_title") } else { s("original_name") };
    let date = if is_movie { s("release_date") } else { s("first_air_date") };
    let genres: Vec<String> = d
        .get("genres")
        .and_then(|v| v.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|g| g.get("name").and_then(|n| n.as_str()).map(str::to_string))
                .collect()
        })
        .unwrap_or_default();
    let out = json!({
        "tmdbId": tmdb_id,
        "title": title,
        "originalTitle": original,
        "year": year_of(&date),
        "date": date,
        "poster": s("poster_path"),
        "backdropPath": s("backdrop_path"),
        "genres": genres,
        "overview": s("overview"),
        "rating": d.get("vote_average").and_then(|v| v.as_f64()).unwrap_or(0.0),
        "votes": d.get("vote_count").and_then(|v| v.as_i64()).unwrap_or(0),
    });
    disk_cache::json_put(&key, &out);
    Some(out)
}

/// 解析剧集单条排期（`next_episode_to_air` / `last_episode_to_air`）。
pub(super) fn parse_ep_air(v: Option<&Value>) -> Option<Value> {
    let obj = v?;
    if obj.is_null() {
        return None;
    }
    let air_date = obj.get("air_date").and_then(|x| x.as_str()).unwrap_or("").trim().to_string();
    let air_date_10: String = air_date.chars().take(10).collect();
    if air_date_10.chars().count() < 10 {
        return None;
    }
    Some(json!({
        "airDate": air_date_10,
        "season": obj.get("season_number").and_then(|x| x.as_i64()).unwrap_or(0),
        "episode": obj.get("episode_number").and_then(|x| x.as_i64()).unwrap_or(0),
        "episodeTitle": obj.get("name").and_then(|x| x.as_str()).unwrap_or(""),
    }))
}

/// 获取 TMDB 剧集/电影的最新排期摘要（含 next_episode_to_air / last_episode_to_air），走 3 小时短缓存。
pub(crate) async fn fetch_schedule_summary(media_type: &str, tmdb_id: i64) -> Option<Value> {
    if tmdb_id <= 0 {
        return None;
    }
    let mt = if media_type == "movie" { "movie" } else { "tv" };
    let key = format!("json:tmdb:sched:v1:{mt}:{tmdb_id}");
    if let Some(v) = disk_cache::json_get(&key, 3 * 24 * 3600) {
        return Some(v);
    }
    let path = format!("/3/{mt}/{tmdb_id}?language={LANG}");
    let d = get_json(&path).await.ok()?;
    let s = |k: &str| d.get(k).and_then(|x| x.as_str()).unwrap_or("").to_string();
    let is_movie = mt == "movie";
    let title = if is_movie {
        let t = s("title");
        if t.is_empty() { s("original_title") } else { t }
    } else {
        let t = s("name");
        if t.is_empty() { s("original_name") } else { t }
    };
    let original = if is_movie { s("original_title") } else { s("original_name") };
    let release_date = if is_movie { s("release_date") } else { s("first_air_date") };
    let next_ep = if is_movie { None } else { parse_ep_air(d.get("next_episode_to_air")) };
    let last_ep = if is_movie { None } else { parse_ep_air(d.get("last_episode_to_air")) };
    let out = json!({
        "tmdbId": tmdb_id,
        "mediaType": mt,
        "title": title,
        "originalTitle": original,
        "poster": s("poster_path"),
        "backdropPath": s("backdrop_path"),
        "releaseDate": release_date,
        "numberOfSeasons": d.get("number_of_seasons").and_then(|v| v.as_i64()).unwrap_or(0),
        "nextEp": next_ep,
        "lastEp": last_ep,
    });
    disk_cache::json_put(&key, &out);
    Some(out)
}

/// 获取指定剧集某季内的分集播出日期列表（走 3 小时缓存）。
pub(super) async fn fetch_season_air_dates(tmdb_id: i64, season: i64) -> Vec<Value> {
    if tmdb_id <= 0 || season <= 0 {
        return Vec::new();
    }
    let key = format!("json:tmdb:sair:v1:{tmdb_id}:{season}");
    if let Some(v) = disk_cache::json_get(&key, 3 * 24 * 3600) {
        return v.as_array().cloned().unwrap_or_default();
    }
    let path = format!("/3/tv/{tmdb_id}/season/{season}?language={LANG}");
    let Ok(d) = get_json(&path).await else {
        return Vec::new();
    };
    let eps: Vec<Value> = d
        .get("episodes")
        .and_then(|v| v.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|e| {
                    let ad = e.get("air_date").and_then(|x| x.as_str()).unwrap_or("").trim();
                    let ad10: String = ad.chars().take(10).collect();
                    if ad10.chars().count() < 10 {
                        return None;
                    }
                    Some(json!({
                        "airDate": ad10,
                        "season": e.get("season_number").and_then(|x| x.as_i64()).unwrap_or(season),
                        "episode": e.get("episode_number").and_then(|x| x.as_i64()).unwrap_or(0),
                        "episodeTitle": e.get("name").and_then(|x| x.as_str()).unwrap_or(""),
                    }))
                })
                .collect()
        })
        .unwrap_or_default();
    let val = Value::Array(eps.clone());
    disk_cache::json_put(&key, &val);
    eps
}

/// 查找订阅条目在 `[start_ymd, end_ymd]` 日历窗口内有更新数据的集数/上映项。
pub(crate) async fn schedule_entries_in_range(
    media_type: &str,
    tmdb_id: i64,
    start_ymd: &str,
    end_ymd: &str,
) -> Option<Value> {
    let mut summary = fetch_schedule_summary(media_type, tmdb_id).await?;
    let mut hits: Vec<Value> = Vec::new();
    let mut seen: std::collections::HashSet<(i64, i64, String)> = std::collections::HashSet::new();

    if media_type == "movie" {
        let rd = summary.get("releaseDate").and_then(|v| v.as_str()).unwrap_or("").trim();
        let d10: String = rd.chars().take(10).collect();
        if d10.chars().count() >= 10 {
            if d10.as_str() >= start_ymd && d10.as_str() <= end_ymd {
                hits.push(json!({
                    "airDate": d10,
                    "season": 0,
                    "episode": 0,
                    "episodeTitle": "电影上映",
                }));
            }
        }
    } else {
        for key in ["nextEp", "lastEp"] {
            if let Some(ep) = summary.get(key).filter(|v| !v.is_null()) {
                let ad = ep.get("airDate").and_then(|v| v.as_str()).unwrap_or("");
                let s_no = ep.get("season").and_then(|v| v.as_i64()).unwrap_or(0);
                let e_no = ep.get("episode").and_then(|v| v.as_i64()).unwrap_or(0);
                if ad >= start_ymd && ad <= end_ymd && seen.insert((s_no, e_no, ad.to_string())) {
                    hits.push(ep.clone());
                }
            }
        }
        // 拉取最近/下一季全集排期，补齐整季在周内的集数（例如连播或已播历史周）
        let mut seasons_to_check: Vec<i64> = Vec::new();
        for key in ["nextEp", "lastEp"] {
            if let Some(s_no) = summary.pointer(&format!("/{key}/season")).and_then(|v| v.as_i64()).filter(|&n| n > 0) {
                if !seasons_to_check.contains(&s_no) {
                    seasons_to_check.push(s_no);
                }
            }
        }
        if seasons_to_check.is_empty() {
            let n = summary.get("numberOfSeasons").and_then(|v| v.as_i64()).unwrap_or(0);
            if n > 0 {
                seasons_to_check.push(n);
            }
        }
        for s_no in seasons_to_check {
            for ep in fetch_season_air_dates(tmdb_id, s_no).await {
                let ad = ep.get("airDate").and_then(|v| v.as_str()).unwrap_or("");
                let e_no = ep.get("episode").and_then(|v| v.as_i64()).unwrap_or(0);
                if ad >= start_ymd && ad <= end_ymd && seen.insert((s_no, e_no, ad.to_string())) {
                    hits.push(ep);
                }
            }
        }
    }

    if let Some(obj) = summary.as_object_mut() {
        obj.insert("weekEpisodes".into(), Value::Array(hits));
    }
    Some(summary)
}

/// 批量获取轻量作品元数据（供社区动态卡片展示海报与年份，复用 30 天磁盘缓存）。
#[tauri::command]
pub async fn tmdb_mini_batch(items: Vec<Value>) -> Result<Value, String> {
    let mut pairs: Vec<(String, i64)> = Vec::new();
    for it in items.into_iter().take(40) {
        let mt = it.get("mediaType").and_then(|v| v.as_str()).unwrap_or("tv");
        let mt = if mt == "movie" { "movie" } else { "tv" }.to_string();
        let tid = it.get("tmdbId").and_then(|v| v.as_i64()).unwrap_or(0);
        if tid > 0 {
            let pair = (mt, tid);
            if !pairs.contains(&pair) {
                pairs.push(pair);
            }
        }
    }
    let sem = std::sync::Arc::new(tokio::sync::Semaphore::new(6));
    let mut futs = Vec::with_capacity(pairs.len());
    for (mt, tid) in pairs {
        let sem = sem.clone();
        futs.push(async move {
            let _permit = sem.acquire().await.ok();
            let v = mini_meta(&mt, tid).await;
            (format!("{mt}:{tid}"), v)
        });
    }
    let mut map = serde_json::Map::new();
    for (k, v) in futures_util::future::join_all(futs).await {
        if let Some(val) = v {
            map.insert(k, val);
        }
    }
    Ok(Value::Object(map))
}

/// Polaris 发现流通用榜单引擎（对标 Polaris 静态榜单配置表，但全部走本项目签名镜像 + disk_cache 缓存）：
///   arg.key                 : 缓存标识（如 "trend_tv_day" / "region_kr_hot" / "net_213"）
///   arg.kind                : "trending_day" | "trending_week" | "discover"
///   arg.mediaType           : "tv" | "movie"
///   arg.sortBy              : 如 "popularity.desc" | "vote_average.desc"
///   arg.voteCountGte        : 最低评分人数
///   arg.dateGteDaysAgo      : 滚动日期起点（今天 - N 天，仅用于 discover）
///   arg.withGenres          : 如 "16"
///   arg.withoutGenres       : 如 "16,10763,10764,10766,10767"
///   arg.withNetworks        : 如 "213" (Netflix)
///   arg.withCompanies       : 如 "10342" (吉卜力)
///   arg.withOriginalLanguage: 如 "ko" | "zh" | "en" | "ja"
///   arg.withOriginCountry   : 如 "CN" | "KR" | "US"
///   arg.animeFilter         : true 时在 trending 结果中过滤 genre_ids 含 16（动画）
///   arg.force               : 跳过本地 TTL 检查（仍带 If-None-Match）
#[tauri::command]
pub async fn tmdb_polaris_shelf(arg: Value) -> Result<Value, String> {
    let key_id = arg.get("key").and_then(|v| v.as_str()).unwrap_or("shelf").trim().to_string();
    let kind = arg.get("kind").and_then(|v| v.as_str()).unwrap_or("discover");
    let is_movie = arg.get("mediaType").and_then(|v| v.as_str()) == Some("movie");
    let mt = if is_movie { "movie" } else { "tv" };
    let anime_filter = arg.get("animeFilter").and_then(|v| v.as_bool()).unwrap_or(false);
    let force = arg.get("force").and_then(|v| v.as_bool()).unwrap_or(false);
    let page = arg.get("page").and_then(|v| v.as_i64()).unwrap_or(1).clamp(1, 5);
    let today = today_ymd();

    let path = match kind {
        "trending_day" => format!("/3/trending/{mt}/day?language={LANG}&page={page}"),
        "trending_week" => format!("/3/trending/{mt}/week?language={LANG}&page={page}"),
        _ => {
            let sort_by = arg.get("sortBy").and_then(|v| v.as_str()).unwrap_or("popularity.desc");
            let mut p = format!("/3/discover/{mt}?sort_by={sort_by}&language={LANG}&page={page}");
            if let Some(vc) = arg.get("voteCountGte").and_then(|v| v.as_i64()).filter(|&n| n > 0) {
                p.push_str(&format!("&vote_count.gte={vc}"));
            }
            if let Some(days_ago) = arg.get("dateGteDaysAgo").and_then(|v| v.as_i64()).filter(|&d| d > 0) {
                let d_days = (mirror_sign::now_secs() / 86_400) as i64 - days_ago;
                let (y, m, d) = civil_from_days(d_days);
                let gte_key = if is_movie { "primary_release_date.gte" } else { "first_air_date.gte" };
                p.push_str(&format!("&{gte_key}={y:04}-{m:02}-{d:02}"));
            }
            for (param, field) in [
                ("with_genres", "withGenres"),
                ("without_genres", "withoutGenres"),
                ("with_networks", "withNetworks"),
                ("with_companies", "withCompanies"),
                ("with_original_language", "withOriginalLanguage"),
                ("with_origin_country", "withOriginCountry"),
            ] {
                if let Some(val) = arg.get(field).and_then(|v| v.as_str()).map(str::trim).filter(|s| !s.is_empty()) {
                    p.push_str(&format!("&{param}={val}"));
                }
            }
            p
        }
    };

    let ttl = if kind.starts_with("trending") {
        DISCOVER_TTL_TRENDING_SECS
    } else {
        DISCOVER_TTL_SEASON_SECS
    };
    // 固定键（不拼 today，避免跨零点强制失效；严格交由 3 天 TTL 控制自动刷新）
    let cache_key = format!("json:tmdb:polaris:v2|{key_id}|{mt}|{kind}|{page}|{anime_filter}");
    let (payload, changed) = disk_cache::json_cached_conditional(
        &cache_key,
        ttl,
        force,
        false,
        |_| true,
        |etag| {
            let path = path.clone();
            let today = today.clone();
            let kind = kind.to_string();
            let key_id = key_id.clone();
            async move {
                match get_json_cond(&path, etag.as_deref()).await? {
                    MirrorGet::NotModified => Ok(disk_cache::Cond::NotModified),
                    MirrorGet::Fresh(mut raw, et) => {
                        if anime_filter {
                            if let Some(arr) = raw.get_mut("results").and_then(|r| r.as_array_mut()) {
                                arr.retain(|it| {
                                    it.get("genre_ids")
                                        .and_then(|g| g.as_array())
                                        .map(|gs| gs.iter().any(|x| x.as_i64() == Some(16)))
                                        .unwrap_or(false)
                                });
                            }
                        }
                        Ok(disk_cache::Cond::Fresh(
                            discover_payload(&raw, is_movie, &today, &kind, &key_id, false, "", "", page),
                            et,
                        ))
                    }
                }
            }
        },
    )
    .await?;

    let mut out = payload;
    if let Value::Object(ref mut m) = out {
        m.insert("changed".into(), json!(changed));
    }
    Ok(out)
}

