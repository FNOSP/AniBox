#!/usr/bin/env node
/**
 * tools/patch-network-smooth.mjs
 *
 * 构建期幂等补丁：根治网盘高码率播放时的后台并发抢流与反复抽搐缓冲问题。
 *
 * 真机日志实证（4K HDR 原盘《沙丘》经百度网盘直链）：
 *   1. thumbz.lua：
 *      - modernz 底栏一闪即发 `prepare`，起播 1 秒（用户未碰进度条）就启动后台 mpv 子进程连网盘；
 *      - HDR / 宽高比元数据迟到导致 25 秒内连杀重启 3 次子进程（r1/r2/r3），白打 12 条 206 连接；
 *      - 鼠标仅路过进度条去点底部按钮即零防抖狂发 8 条整文件 206 连接，且主播放器陷入
 *        paused-for-cache 缓冲时子进程仍霸占连接抢带宽。
 *      → 修复（lc-3163-thumbz-net-guard）：
 *        · 网络流禁止 `prepare` 预热 spawn（绝不提前建连）；
 *        · 网络流 `hover` 增加 350ms 悬停防抖（路过进度条点按钮 0 建连）；
 *        · 监听 `paused-for-cache` 与 `demuxer-cache-duration`：缓冲触发立刻 stop_renderer 断流让带宽，
 *          进入 45s 冷却期；播放中缓冲 <15s 时暂缓发起缩略图拉流；
 *        · 网络流子进程 `idle_quit` 缩短至 20s，快速归还网盘并发配额。
 *   2. uosc_danmaku（apis/dandanplay.lua + main.lua）：
 *      - 电影无集号时 `match_anime` 直接失败、`load_danmaku_for_url` 绕过标题匹配，
 *        起播第 5.9 秒用 `curl --range 0-16777215` 从网盘硬下 16MB 算 MD5，狂抢 16.4 秒 1MB/s 带宽。
 *      → 修复（lc-3163-danmaku-net-hash）：
 *        · `match_anime` / `match_episode` 支持电影无集号模式（优先匹配 movie 单集条目）；
 *        · 网络流电影同样优先按片名调用 `match_anime`（0 字节视频流）；
 *        · 仅当按片名失败且主播放器缓冲充裕（>=20s 且未缓冲暂停）时才延迟回退 16MB hash；
 *          若持续弱网或已有 B站/自建源弹幕则直接跳过 hash 拉流，绝不抢主播放带宽。
 *   3. mpv.conf（lc-3163-cache-wait）：
 *      - 补充 `cache-pause-wait=3`（消除缓冲刚回 0.042s 就反复启停的锯齿抽搐）与
 *        `stream-buffer-size=512KiB`（配合代理分块滑窗提高高码率 4K 吞吐）。
 */
import fs from "node:fs";
import path from "node:path";
import url from "node:url";

const root = path.resolve(path.dirname(url.fileURLToPath(import.meta.url)), "..");
const PC = path.join(root, "third_party", "fntv-mpv", "portable_config");

if (!fs.existsSync(PC)) {
  console.log(`[patch-network-smooth] ${PC} 不存在（配置包未就位），跳过`);
  process.exit(0);
}

function patchFile(relPath, marker, edits) {
  const target = path.join(PC, relPath);
  if (!fs.existsSync(target)) {
    console.error(`[patch-network-smooth] 目标不存在：${target}`);
    return false;
  }
  let text = fs.readFileSync(target, "utf8");
  if (text.includes(marker)) {
    console.log(`[patch-network-smooth] ${relPath} 已含 ${marker}，跳过`);
    return true;
  }
  const crlf = text.includes("\r\n");
  const fix = (s) => (crlf ? s.replace(/\r?\n/g, "\r\n") : s);
  for (const e of edits) {
    if (e.skipIfPresent && text.includes(fix(e.skipIfPresent))) continue;
    const candidates = Array.isArray(e.from) ? e.from : [e.from];
    let matched = null;
    for (const cand of candidates) {
      const from = fix(cand);
      const idx = text.indexOf(from);
      if (idx >= 0) {
        if (idx !== text.lastIndexOf(from)) {
          console.error(`[patch-network-smooth] ${relPath} 靶串不唯一（${e.name}）`);
          return false;
        }
        matched = { idx, len: from.length };
        break;
      }
    }
    if (!matched) {
      if (e.optional && text.includes(fix(e.to))) continue;
      console.error(`[patch-network-smooth] ${relPath} 找不到靶串（${e.name}）`);
      return false;
    }
    text = text.slice(0, matched.idx) + fix(e.to) + text.slice(matched.idx + matched.len);
  }
  fs.writeFileSync(target, text, "utf8");
  console.log(`[patch-network-smooth] 已更新 ${relPath}（${edits.length} 处，${marker}）`);
  return true;
}

let ok = true;

// ── 1) scripts/thumbz.lua：网络流防抢流与缓冲熔断 ──────────────────────────
ok =
  patchFile("scripts/thumbz.lua", "lc-3163-thumbz-net-guard", [
    {
      name: "声明网络流防抢流状态变量与工具函数",
      from: `local poll_timer, rest_timer, config_timer
local reconfigure`,
      to: `local poll_timer, rest_timer, config_timer, net_hover_timer
local reconfigure
-- [lc-3163-thumbz-net-guard] 网络流防抢流保护态：
--   · 网络流禁止 prepare 预热建连，避免底栏一闪 / HDR 延迟稳定连起 3 个子进程抢网盘带宽；
--   · 缓冲暂停（paused-for-cache）立刻断开缩略图子进程并进入 45s 冷却期；
--   · 悬停进度条需停稳 350ms 才发起网络抓帧，避免鼠标路过进度条去点按钮时狂发 206 请求。
local net_cooldown_until = 0
local net_hover_pending = nil

local function is_net_stream()
    return props["demuxer-via-network"] == true
end

local function net_thumb_blocked()
    if not is_net_stream() then return false end
    if props["paused-for-cache"] then return true end
    if mp.get_time() < net_cooldown_until then return true end
    if not props.pause then
        local cd = tonumber(props["demuxer-cache-duration"])
        if cd ~= nil and cd < 15 then return true end
    end
    return false
end`,
    },
    {
      name: "网络流子进程缩短 idle_quit 至 20s 及时归还网盘连接",
      from: `    f:write(string.format(scheduler_source, files.cmd, files.res, files.out_prefix, base .. "_", math.floor(o.idle_quit),
                          tostring(is_windows)))`,
      to: `    local eff_idle = math.floor(o.idle_quit)
    if is_net_stream() and (eff_idle == 0 or eff_idle > 20) then eff_idle = 20 end
    f:write(string.format(scheduler_source, files.cmd, files.res, files.out_prefix, base .. "_", eff_idle,
                          tostring(is_windows)))`,
    },
    {
      name: "spawn 入口守门：缓冲期/冷却期拒绝拉起网络流子进程",
      from: `local function spawn(time)
    if spawned or broken or disabled or not size then return false end`,
      to: `local function spawn(time)
    if spawned or broken or disabled or not size then return false end
    if net_thumb_blocked() then return false end`,
    },
    {
      name: "hover 对网络流增加 350ms 悬停防抖与缓冲期抑制",
      from: `    if slot ~= last_slot then
        last_slot = slot
        if not final then
            if exact_mode() then
                request(time, slot, "exact")
            elseif fast_render_helps(time, d) then
                request(time, slot, "fast")
            end
        end
    end
end`,
      to: `    if slot ~= last_slot then
        last_slot = slot
        if not final then
            if is_net_stream() then
                net_hover_pending = {time = time, slot = slot, d = d}
                net_hover_timer:kill()
                if not net_thumb_blocked() then
                    net_hover_timer:resume()
                end
            elseif exact_mode() then
                request(time, slot, "exact")
            elseif fast_render_helps(time, d) then
                request(time, slot, "fast")
            end
        end
    end
end`,
    },
    {
      name: "hide 同步取消待发网络悬停防抖",
      from: `local function hide()
    visible = false
    want, last_slot, resting = nil, nil, false
    rest_timer:kill()
    remove_overlay()`,
      to: `local function hide()
    visible = false
    want, last_slot, resting, net_hover_pending = nil, nil, false, nil
    rest_timer:kill()
    if net_hover_timer then net_hover_timer:kill() end
    remove_overlay()`,
    },
    {
      name: "prepare 对网络流彻底禁止预热建连",
      from: `local function prepare()
    if disabled then return end
    interest = mp.get_time()
    if not spawned then spawn(mp.get_property_number("time-pos", 0) or 0) end`,
      to: `local function prepare()
    if disabled then return end
    interest = mp.get_time()
    -- [lc-3163-thumbz-net-guard] 网络流绝不在底栏出现时预拉后台子进程（避免与主播放抢网盘连接）
    if is_net_stream() then return end
    if not spawned then spawn(mp.get_property_number("time-pos", 0) or 0) end`,
    },
    {
      name: "初始化网络悬停防抖定时器并监听 paused-for-cache / demuxer-cache-duration",
      from: `config_timer = mp.add_timeout(0.05, reconfigure)
config_timer:kill()`,
      to: `config_timer = mp.add_timeout(0.05, reconfigure)
config_timer:kill()
net_hover_timer = mp.add_timeout(0.35, function()
    local p = net_hover_pending
    net_hover_pending = nil
    if not p or not visible or not want or disabled or net_thumb_blocked() then return end
    local _, d, final = best_for(p.time)
    if final then return end
    if exact_mode() then
        request(p.time, p.slot, "exact")
    elseif fast_render_helps(p.time, d) then
        request(p.time, p.slot, "fast")
    end
end)
net_hover_timer:kill()
mp.observe_property("paused-for-cache", "bool", function(_, pfc)
    props["paused-for-cache"] = pfc == true
    if pfc and is_net_stream() then
        net_cooldown_until = mp.get_time() + 45
        net_hover_pending = nil
        if net_hover_timer then net_hover_timer:kill() end
        if spawned then
            msg.info("[thumbz] 检测到网络流缓冲暂停，断开缩略图子进程让出带宽（冷却 45s）")
            stop_renderer()
        end
    end
end)
mp.observe_property("demuxer-cache-duration", "number", function(_, dur)
    props["demuxer-cache-duration"] = dur
end)`,
    },
  ]) && ok;

// ── 2) scripts/uosc_danmaku/apis/dandanplay.lua：match_anime 支持电影无集号 ──
ok =
  patchFile("scripts/uosc_danmaku/apis/dandanplay.lua", "lc-3163-danmaku-net-hash", [
    {
      name: "match_episode 支持无集号电影匹配单集条目",
      from: `        local matched = false
        for _, episode in ipairs(data.bangumi.episodes) do
            local ep_num = tonumber(episode.episodeNumber)
            if ep_num and ep_num == tonumber(episode_num) then
                DANMAKU.anime = animeTitle
                DANMAKU.episode = episode.episodeTitle
                set_episode_id(episode.episodeId)
                matched = true
                if on_done then on_done(true, episode.episodeId) end
                break
            end
        end`,
      to: `        local matched = false
        -- [lc-3163-danmaku-net-hash] 电影无集号时直接命中唯一正片条目（或 episodeNumber==1），无需下 16MB 视频头
        if episode_num == nil and #data.bangumi.episodes == 1 then
            local ep = data.bangumi.episodes[1]
            DANMAKU.anime = animeTitle
            DANMAKU.episode = ep.episodeTitle
            set_episode_id(ep.episodeId)
            matched = true
            if on_done then on_done(true, ep.episodeId) end
        else
            local want_num = tonumber(episode_num)
            for _, episode in ipairs(data.bangumi.episodes) do
                local ep_num = tonumber(episode.episodeNumber)
                if (want_num and ep_num and ep_num == want_num)
                    or (want_num == nil and ep_num == 1) then
                    DANMAKU.anime = animeTitle
                    DANMAKU.episode = episode.episodeTitle
                    set_episode_id(episode.episodeId)
                    matched = true
                    if on_done then on_done(true, episode.episodeId) end
                    break
                end
            end
        end`,
    },
    {
      name: "match_anime 允许仅含片名的电影走按标题匹配（优先 movie 类型）",
      from: `    if not title or title == "" or not episode_num then
        msg.info("无法解析剧集信息")
        dd_auto_notice("无法从文件名解析番名或集数，自动匹配跳过")
        if on_done then on_done(false, "无法解析番名或集数") end
        return
    end

    if title:match("OVA") or title:match("OAD") then
        anime_type = "ova"
    end`,
      to: `    if (not title or title == "") then
        local mt = mp.get_property("media-title") or ""
        if mt ~= "" and not mt:match("^https?://") then
            title = mt:gsub("%.%w+$", "")
        end
    end
    if not title or title == "" then
        msg.info("无法解析剧集信息")
        dd_auto_notice("无法从文件名解析番名，自动匹配跳过")
        if on_done then on_done(false, "无法解析番名") end
        return
    end

    local is_movie_mode = (episode_num == nil)
    if title:match("OVA") or title:match("OAD") then
        anime_type = "ova"
    elseif is_movie_mode then
        anime_type = "movie"
    end`,
    },
  ]) && ok;

// ── 3) scripts/uosc_danmaku/main.lua：电影网络流优先按片名匹配，绝不首秒硬下 16MB ──
ok =
  patchFile("scripts/uosc_danmaku/main.lua", "lc-3163-danmaku-net-hash", [
    {
      name: "load_danmaku_for_url 电影网络流优先 match_anime，仅在缓冲充裕时才延迟回退 16MB hash",
      from: `    get_danmaku_with_hash(filename, path)
    addon_danmaku()
end`,
      to: `    -- [lc-3163-danmaku-net-hash] 网络流电影优先走按片名匹配（0 字节视频流下载），
    -- 彻底消除起播前 16 秒 curl --range 0-16777215 抢网盘带宽导致主播放缓冲卡顿。
    local function deferred_hash_fallback()
        local waited = 0
        local function check_and_run()
            if mp.get_property("path") ~= path then return end
            -- 若已有 B站 / 自建源弹幕或弹弹play 已就绪，不再额外下载 16MB 视频头
            if type(COMMENTS) == "table" and #COMMENTS > 0 then
                msg.info("[uosc_danmaku] 网络流已通过片名/补源获取弹幕，跳过 16MB hash 下载")
                return
            end
            local pfc = mp.get_property_bool("paused-for-cache", false)
            local cd = mp.get_property_number("demuxer-cache-duration", 0) or 0
            if (not pfc) and cd >= 20 then
                get_danmaku_with_hash(filename, path)
                return
            end
            waited = waited + 3
            if waited <= 15 then
                mp.add_timeout(3, check_and_run)
            else
                msg.info("[uosc_danmaku] 弱网缓冲期跳过 16MB hash 下载，优先保障视频流畅播放")
            end
        end
        mp.add_timeout(3, check_and_run)
    end
    if type(match_anime) == "function" then
        match_anime(function(ok_match)
            if not ok_match then
                deferred_hash_fallback()
            end
        end)
    else
        deferred_hash_fallback()
    end
    addon_danmaku()
end`,
    },
  ]) && ok;

// ── 4) mpv.conf：流缓冲与防锯齿抽搐等待阈值 ───────────────────────────────
ok =
  patchFile("mpv.conf", "lc-3163-cache-wait", [
    {
      name: "调整 stream-buffer-size=512KiB 并补充 cache-pause-wait=3",
      from: `demuxer-max-bytes=128MiB
demuxer-max-back-bytes=32MiB
demuxer-readahead-secs=120
stream-buffer-size=256KiB`,
      to: `demuxer-max-bytes=128MiB
demuxer-max-back-bytes=32MiB
demuxer-readahead-secs=120
# [lc-3163-cache-wait] 提高流块读取吞吐并设置缓冲恢复门槛 3s，避免网盘波动时 0.04s 反复进出 buffering 抽搐
stream-buffer-size=512KiB
cache-pause-wait=3`,
    },
  ]) && ok;

// ── 5) scripts/uosc_danmaku/apis/dandanplay.lua：电影无集号模式严禁误配动漫剧集 ──
ok =
  patchFile("scripts/uosc_danmaku/apis/dandanplay.lua", "lc-3165-movie-strict-match", [
    {
      name: "电影模式不回退到 tvseries 番剧且单候选也校验片名相似度",
      from: `        -- 剧集无结果时，退而求其次尝试电影类型或全部条目
        local search_list, list_count = animes, type_count
        if type_count == 0 and #movie_animes == 1 then
            search_list = movie_animes
            list_count = 1
        elseif type_count == 0 and #data.animes > 0 then
            search_list = data.animes
            list_count = #data.animes
        end

        if list_count == 1 then
            match_episode(search_list[1].animeTitle, search_list[1].bangumiId, episode_num, on_done)`,
      to: `        -- [lc-3165-movie-strict-match] 剧集无结果时可尝试电影/全部条目，但电影无集号模式
        -- 严禁回落到 tvseries 动漫（如真人电影《沙丘》误配成《鲸鱼之子们在沙丘上歌唱》污染弹幕池）
        local search_list, list_count = animes, type_count
        if not is_movie_mode then
            if type_count == 0 and #movie_animes == 1 then
                search_list = movie_animes
                list_count = 1
            elseif type_count == 0 and #data.animes > 0 then
                search_list = data.animes
                list_count = #data.animes
            end
        end

        if list_count == 1 then
            if is_movie_mode then
                local at = tostring(search_list[1].animeTitle or "")
                local s = (at == title) and 1.0 or jaro_winkler(title, at)
                if s < 0.72 then
                    msg.info(("电影严格匹配拒绝低相似度候选: %s vs %s (score=%.2f)"):format(title, at, s))
                    if on_done then on_done(false, "电影候选相似度不足") end
                    return
                end
            end
            match_episode(search_list[1].animeTitle, search_list[1].bangumiId, episode_num, on_done)`,
    },
  ]) && ok;

process.exit(ok ? 0 : 1);
