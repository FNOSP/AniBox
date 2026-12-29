#!/usr/bin/env node
// [lc-2719] 构建期补丁：mpv 弹幕高刷流畅度、倍速防重叠与去刷屏修复。
//
// 为什么必须是构建期补丁：third_party/ 不入库，CI 每次从 R2 配置包
// （fntv-mpv-config.zip）解压覆盖。本脚本在 stage-bundle-resources.mjs 中自动执行，
// 保证 Windows 本地与 Linux/macOS CI 打包都能一致带上本修复。
//
// 包含 5 处幂等修复：
//   1. uosc_danmaku/modules/render.lua：
//      - get_target_refresh_rate() 改为严格显示器整数分频（自动上限 120.5Hz：
//        144→72、160→80、165→82.5、240→120；手动 max_refresh 也吸附整数分频），
//        并读取内核 option-info 上限；
//      - write_render_file() 在倍速拉伸（scroll_speed_factor > 1.01）时按拉伸后的
//        实际持续时间与宽度动态重排轨道，消除同轨叠字/重影闪烁；写入改为原子临时文件替换。
//   2. uosc_danmaku/modules/options.lua：max_refresh 默认改为 0（自动整数分频）。
//   3. script-opts/uosc_danmaku.conf：max_refresh=0。
//   4. uosc_danmaku/modules/parse.lua：保留滚动弹幕精确小数秒时间，去掉整秒取整。
//   5. scripts/hdr_mode.lua：缓存去重 user-data/display-info/hdr-status，
//      消除 hdr-compute-peak=yes 下每帧重复写入（21 分钟 27,292 次 → 1 次）。
import fs from "node:fs";
import path from "node:path";
import url from "node:url";

const root = path.resolve(path.dirname(url.fileURLToPath(import.meta.url)), "..");
const PC = path.join(root, "third_party", "fntv-mpv", "portable_config");

if (!fs.existsSync(PC)) {
  console.log(`[patch-danmaku-smooth] ${PC} 不存在（配置包未就位），跳过`);
  process.exit(0);
}

const MARKER = "[lc-2719]";

function patchFile(relPath, edits, customMarker) {
  const marker = customMarker || MARKER;
  const target = path.join(PC, relPath);
  if (!fs.existsSync(target)) {
    console.warn(`[patch-danmaku-smooth] 目标不存在，跳过：${relPath}`);
    return true;
  }
  let text = fs.readFileSync(target, "utf8");
  if (text.includes(marker)) {
    console.log(`[patch-danmaku-smooth] ${relPath} 已含 ${marker}，跳过`);
    return true;
  }
  const crlf = text.includes("\r\n");
  const adapt = (s) => (crlf ? s.replace(/\r?\n/g, "\r\n") : s);
  for (const e of edits) {
    if (e.regex) {
      const m = text.match(e.regex);
      if (!m) {
        console.error(`[patch-danmaku-smooth] ${relPath}：未匹配正则（${e.name}）`);
        return false;
      }
      text = text.replace(e.regex, () => adapt(e.to));
      continue;
    }
    const from = adapt(e.from);
    const idx = text.indexOf(from);
    if (idx < 0) {
      console.error(`[patch-danmaku-smooth] ${relPath}：未找到靶串（${e.name}）`);
      return false;
    }
    text = text.slice(0, idx) + adapt(e.to) + text.slice(idx + from.length);
  }
  fs.writeFileSync(target, text, "utf8");
  console.log(`[patch-danmaku-smooth] 已修复：${relPath}（${edits.length} 处，${marker}）`);
  return true;
}

let ok = true;

// 1) render.lua：内核刷新上限探测 + 严格整数分频 + 倍速防重叠重排 + 原子写盘
ok = patchFile(path.join("scripts", "uosc_danmaku", "modules", "render.lua"), [
  {
    name: "write_render_file 倍速防重叠轨道重排与原子写盘",
    regex: /    local lines, count = \{\}, 0[\s\S]*?return true(?=\r?\nend)/,
    to: `    local speed_factor = scroll_speed_factor()
    local relayout_slots = nil
    local relayout_rows = 0
    if speed_factor > 1.01 then
        -- [lc-2719] 倍速墙钟恒速拉伸后按实际 dur 与宽度重排不重叠轨道；1.0x 沿用原坐标
        local lane_h = math.max(1, fontsize)
        relayout_rows = math.max(1, math.floor(displayarea / lane_h))
        relayout_slots = {}
        for i = 1, relayout_rows do
            relayout_slots[i] = { time = -1, end_time = -1, velocity = 0, length = 0 }
        end
    end

    local function alloc_scaled_y(start_t, dur, x1, x2)
        local span = math.max(1, x1 - x2)
        local text_len = math.max(0, span - 1920)
        local vel = span / math.max(0.001, dur)
        local end_t = start_t + dur
        local pad = math.max(12, fontsize * 0.4)
        for i = 1, relayout_rows do
            local s = relayout_slots[i]
            if s.time < 0 then
                s.time, s.end_time, s.velocity, s.length = start_t, end_t, vel, text_len
                return 1 + (i - 1) * fontsize
            end
            local dt = start_t - s.time
            if dt >= 0 then
                local gap_enter = dt * s.velocity - (s.length + pad)
                if gap_enter >= 0 then
                    local no_catch = (vel <= s.velocity) or ((s.end_time - start_t) * vel <= 1920)
                    if no_catch then
                        s.time, s.end_time, s.velocity, s.length = start_t, end_t, vel, text_len
                        return 1 + (i - 1) * fontsize
                    end
                end
            end
        end
        return nil
    end

    local lines, count = {}, 0
    for _, event in ipairs(COMMENTS or {}) do
        local delay = get_delay_for_time(DELAYS, event.start_time)
        local start_t = event.start_time + delay
        local end_t = event.end_time + delay
        if end_t > 0 then
            if start_t < 0 then start_t = 0 end
            local text = (event.text or ""):gsub("&#%d+;", "")
            local an = (event.style ~= "SP" and event.style ~= "MSG") and 8 or 7
            local line
            local x1, y1, x2, y2 = parse_move_tag(text)
            if x1 then
                local dur = (end_t - start_t) * scroll_speed_factor()
                local target_y = y1
                if relayout_slots then
                    target_y = alloc_scaled_y(start_t, dur, x1, x2)
                end
                if target_y and target_y <= displayarea then
                    local clean = text:gsub("\\\\move%(.-%)", "")
                    local dur_ms = math.max(1, math.floor(dur * 1000 + 0.5))
                    line = string.format("Dialogue: 0,%s,%s,%s,,0,0,0,,{\\\\an%d\\\\move(%s,%s,%s,%s,0,%d)}%s",
                        seconds_to_time(start_t), seconds_to_time(start_t + dur), event.style or "Default",
                        an, x1, target_y, x2, target_y, dur_ms, clean)
                end
            else
                local _, cy = text:match("\\\\pos%((%-?[%d%.]+),%s*(%-?[%d%.]+).*%)")
                if cy and tonumber(cy) <= displayarea then
                    line = string.format("Dialogue: 0,%s,%s,%s,,0,0,0,,{\\\\an%d}%s",
                        seconds_to_time(start_t), seconds_to_time(end_t), event.style or "Default",
                        an, text)
                end
            end
            if line then
                count = count + 1
                lines[#lines + 1] = line
            end
        end
    end

    local out_path = get_render_ass_path()
    local tmp_path = out_path .. ".tmp"
    local f = io.open(tmp_path, "wb")
    if not f then
        f = io.open(out_path, "wb")
        if not f then
            msg.warn("[lc-1273] 渲染 ASS 写入失败: " .. out_path)
            return nil
        end
        f:write(header .. table.concat(lines, "\\n"))
        f:close()
    else
        f:write(header .. table.concat(lines, "\\n"))
        f:close()
        os.remove(out_path)
        if not os.rename(tmp_path, out_path) then
            local fb = io.open(out_path, "wb")
            if fb then
                fb:write(header .. table.concat(lines, "\\n"))
                fb:close()
            end
            os.remove(tmp_path)
        end
    end
    msg.info(string.format("[lc-1273] 渲染 ASS 重建: %d/%d 条弹幕 → %s",
        count, COMMENTS and #COMMENTS or 0, out_path))
    return true`,
  },
  {
    name: "native_refresh_ceiling 探测",
    from: `local native_refresh_available = mp.get_property_native(REFRESH_OPTION) ~= nil`,
    to: `local native_refresh_available = mp.get_property_native(REFRESH_OPTION) ~= nil
local native_refresh_ceiling = 240
if native_refresh_available then
    local info = mp.get_property_native('option-info/' .. REFRESH_OPTION)
    local ceiling = type(info) == 'table' and tonumber(info.max)
    if ceiling and ceiling > 0 and ceiling < math.huge then
        native_refresh_ceiling = ceiling
    end
end`,
  },
  {
    name: "get_target_refresh_rate 严格整数分频",
    regex: /local function get_target_refresh_rate\(\)[\s\S]*?return rate\r?\nend/,
    to: `-- [lc-2719] 副字幕重绘目标频率：严格按显示器刷新率整数分频（默认上限 120.5Hz）
local function get_target_refresh_rate()
    local display_fps = mp.get_property_number("display-fps")
    local cap = tonumber(options.max_refresh) or 0
    local ceiling = (cap > 0) and cap or 120.5
    if native_refresh_ceiling and native_refresh_ceiling > 0 and ceiling > native_refresh_ceiling then
        ceiling = native_refresh_ceiling
    end
    if not display_fps or display_fps <= 0 then
        return math.min(60, ceiling)
    end
    local divisor = math.max(1, math.ceil(display_fps / ceiling - 0.001))
    return display_fps / divisor
end`,
  },
]) && ok;

// 2) options.lua：max_refresh 默认改为 0
ok = patchFile(path.join("scripts", "uosc_danmaku", "modules", "options.lua"), [
  {
    name: "max_refresh 默认改 0",
    from: `    max_refresh = 60,`,
    to: `    -- [lc-2719] 0=自动按显示器整数分频（≤120.5Hz：144→72、160→80、165→82.5、240→120）
    max_refresh = 0,`,
  },
]) && ok;

// 3) uosc_danmaku.conf：max_refresh=0
ok = patchFile(path.join("script-opts", "uosc_danmaku.conf"), [
  {
    name: "max_refresh=0",
    from: `max_refresh=60`,
    to: `# [lc-2719] 0=自动按显示器整数分频且 ≤120.5Hz
max_refresh=0`,
  },
]) && ok;

// 4) parse.lua：保留滚动弹幕小数秒时间
ok = patchFile(path.join("scripts", "uosc_danmaku", "modules", "parse.lua"), [
  {
    name: "去掉滚动弹幕整秒取整",
    from: `        local time = d.type == 1 and math.floor(d.time + 0.5) or d.time`,
    to: `        -- [lc-2719] 保留滚动弹幕原始小数秒时间，避免整秒扎堆爆发
        local time = d.time`,
  },
]) && ok;

// 5) hdr_mode.lua：去重 user-data/display-info/hdr-status 写入
ok = patchFile(path.join("scripts", "hdr_mode.lua"), [
  {
    name: "refresh_hdr_status 缓存去重",
    from: `local function refresh_hdr_status()
    local tp = mp.get_property_native('video-target-params') or {}
    local gamma = tostring(tp.gamma or '')
    local label = gamma == 'pq' and 'HDR 输出' or 'SDR 输出'
    pcall(function() mp.set_property('user-data/display-info/hdr-status', label) end)
end`,
    to: `-- [lc-2719] 缓存去重，避免 hdr-compute-peak=yes 下每帧刷写属性
local last_hdr_status = nil
local function refresh_hdr_status()
    local tp = mp.get_property_native('video-target-params') or {}
    local gamma = tostring(tp.gamma or '')
    local label = gamma == 'pq' and 'HDR 输出' or 'SDR 输出'
    if label == last_hdr_status then return end
    last_hdr_status = label
    pcall(function() mp.set_property('user-data/display-info/hdr-status', label) end)
end`,
  },
]) && ok;

// 6) [lc-3159-osd-smooth] 开启双语次字幕回退 OSD 兼容路径时的流畅度根治：
//    - 预解析全部事件坐标 + O(log N) 二分窗口索引（50,000 条弹幕 0 正则，耗时从 ~80ms 降至 <0.2ms）；
//    - 墙钟平滑外推时钟（摆脱 24fps 视频帧跳步，双语模式下依然丝滑匀速）；
//    - OSD 定时器改用显示器整数分频（≤80.5Hz：160→80、144→72、120→60、60→60），不 160Hz 打爆 libass；
//    - 次字幕关闭后自动恢复原生 ASS 副字幕轨。
ok = patchFile(
  path.join("scripts", "uosc_danmaku", "modules", "render.lua"),
  [
    {
      name: "OSD 兼容路径二分预解析缓存与墙钟平滑外推",
      from: `function render(pos_arg)
    -- [lc-1351] 轨道模式下 libass 按帧 pts 自渲染（seek/暂停/续播均自动对齐），
    -- OSD 定时器路径整体旁路。此函数保留给 OSD 回退路径调用。
    if ass_track_active then return end
    -- [lc-1273] 滤镜路径下无需逐 tick 重画：seek/暂停/续播的弹幕位置由 libass
    -- 按帧 pts 自行对齐。此函数保留给 OSD 回退路径（定时器/换文件/seek 调用）
    if filter_available then return end
    if COMMENTS == nil then return end

    local pos, err = mp.get_property_number('time-pos')
    if err ~= nil then
        return msg.error(err)
    end

    local delay = get_delay_for_time(DELAYS, pos)

    local fontname = options.fontname
    -- [lc-1300] OSD 回退路径同样回退原版字号行为
    local fontsize = tonumber(options.fontsize) or 30
    local alpha = string.format("%02X", (1 - tonumber(options.opacity)) * 255)

    local width, height = 1920, 1080
    local ratio = osd_width / osd_height
    if width / height < ratio then
        height = width / ratio
        fontsize = fontsize - ratio * 2
    end

    local ass_events = {}

    -- [lc-1861] 滚动弹幕可见窗口与位移同口径拉伸：倍速下 duration 已 ×scroll_speed_factor，
    -- 若这里仍按原始 end_time 截断，滚动弹幕会在走完一屏前（progress<1）就消失。
    -- 静态（顶部/底部，无 \\move）沿用 lc-1837「不受倍速影响」的约定，窗口不变。
    local speed_factor = scroll_speed_factor()
    for _, event in ipairs(COMMENTS) do
        local vis_end = event.end_time
        if parse_move_tag(event.text) then
            vis_end = event.start_time + (event.end_time - event.start_time) * speed_factor
        end
        if pos >= event.start_time + delay and pos <= vis_end + delay then
            local text = parse_comment(event, pos, height, delay)
            if text then
                text = text:gsub("&#%d+;","")
            end
            -- [lc-1303] 这里原先把文本里所有 \\fs 乘 1.5，已删除。聚合弹幕的内联
            --   {\\fsN} 是排版端算好的字号（≤ 基础字号 ×1.3），再乘 1.5 会让它比排版
            --   假设的宽 50%、高 50% —— 同一行内压到相邻弹幕、也盖住上下轨道的字。
            --   行高按 1.3× 建（DanmakuArray:new），字号必须与排版口径一致。

            -- 构建 ASS 字符串
            local ass_text = text and string.format("{\\\\rDefault\\\\fn%s\\\\fs%d\\\\c&HFFFFFF&\\\\alpha&H%s\\\\bord%s\\\\shad%s\\\\b%s\\\\q2}%s",
                fontname, fontsize, alpha, options.outline, options.shadow, options.bold and "1" or "0", text)

            table.insert(ass_events, ass_text)
        end
    end

    overlay.res_x = width
    overlay.res_y = height
    overlay.data = table.concat(ass_events, '\\n')
    overlay:update()
end

timer = mp.add_periodic_timer(INTERVAL, render, true)`,
      to: `-- [lc-3159-osd-smooth] OSD 兼容路径预解析缓存 + O(log N) 二分窗口 + 墙钟平滑外推：
-- 彻底根治开启双语次字幕后 5 万条弹幕每帧全表正则扫描卡顿及 24fps 视频帧跳步问题
local osd_cache_src = nil
local osd_cache_len = -1
local osd_cache_items = nil
local osd_cache_max_dur = 16.0
local osd_clock_raw = nil
local osd_clock_wall = 0
local osd_clock_speed = 1

local function reset_osd_render_state()
    osd_cache_src = nil
    osd_cache_len = -1
    osd_cache_items = nil
    osd_cache_max_dur = 16.0
    osd_clock_raw = nil
    osd_clock_wall = 0
    osd_clock_speed = 1
end

local function ensure_osd_cache()
    local total = #COMMENTS
    if osd_cache_src == COMMENTS and osd_cache_len == total and osd_cache_items then
        return osd_cache_items, osd_cache_max_dur
    end
    local items = {}
    local max_dur = 12.0
    for i = 1, total do
        local ev = COMMENTS[i]
        local txt = ev.text or ""
        local x1, y1, x2, y2 = parse_move_tag(txt)
        local s = ev.start_time or 0
        local e = ev.end_time or s
        local d = e - s
        if d < 0.001 then d = 0.001 end
        if d > max_dur then max_dur = d end
        local an = (ev.style ~= "SP" and ev.style ~= "MSG") and 8 or 7
        if x1 then
            local clean = txt:gsub("\\\\move%(.-%)", ""):gsub("&#%d+;", "")
            items[i] = {
                s = s, e = e, d = d, move = true,
                x1 = x1, y1 = y1, dx = x2 - x1, dy = y2 - y1,
                an = an, txt = clean,
            }
        else
            local _, cy = txt:match("\\\\pos%((%-?[%d%.]+),%s*(%-?[%d%.]+).*%)")
            local clean = txt:gsub("&#%d+;", "")
            items[i] = {
                s = s, e = e, d = d, move = false,
                py = tonumber(cy),
                an = an, txt = clean,
            }
        end
    end
    osd_cache_src = COMMENTS
    osd_cache_len = total
    osd_cache_items = items
    osd_cache_max_dur = math.min(max_dur, 60.0)
    return items, osd_cache_max_dur
end

local function get_smooth_osd_pos(raw_pos)
    local now = (mp.get_time and mp.get_time()) or 0
    local sp = tonumber(mp.get_property_number("speed") or 1) or 1
    if sp <= 0 then sp = 1 end
    if pause or osd_clock_raw == nil
        or math.abs(raw_pos - osd_clock_raw) > 0.0005
        or math.abs(sp - osd_clock_speed) > 0.001
        or now < osd_clock_wall then
        osd_clock_raw = raw_pos
        osd_clock_wall = now
        osd_clock_speed = sp
        return raw_pos
    end
    local dt = now - osd_clock_wall
    if dt < 0 then dt = 0 end
    if dt > 0.10 then dt = 0.10 end
    return raw_pos + dt * sp
end

local function get_osd_timer_interval()
    local display_fps = mp.get_property_number("display-fps")
    if not display_fps or display_fps <= 0 then return 1 / 60 end
    -- 上限 80.5Hz 严格显示器整数分频（160→80、144→72、120→60、60→60），丝滑且不打爆 libass
    local divisor = math.max(1, math.ceil(display_fps / 80.5 - 0.001))
    local hz = display_fps / divisor
    local interval = 1 / math.max(1, hz)
    if interval < 0.005 then interval = 0.005 end
    return interval
end

local function sync_osd_timer_rate(resume_if_active)
    local interval = get_osd_timer_interval()
    if timer then timer:kill() end
    timer = mp.add_periodic_timer(interval, render, true)
    if resume_if_active and ENABLED and not pause and COMMENTS ~= nil and not ass_track_active and not filter_available then
        timer:resume()
    end
end

function render(pos_arg)
    -- [lc-1351] 轨道模式下 libass 按帧 pts 自渲染（seek/暂停/续播均自动对齐），
    -- OSD 定时器路径整体旁路。此函数保留给 OSD 回退路径调用。
    if ass_track_active then return end
    -- [lc-1273] 滤镜路径下无需逐 tick 重画：seek/暂停/续播的弹幕位置由 libass
    -- 按帧 pts 自行对齐。此函数保留给 OSD 回退路径（定时器/换文件/seek 调用）
    if filter_available then return end
    if COMMENTS == nil then return end

    local raw_pos, err = mp.get_property_number('time-pos')
    if err ~= nil or raw_pos == nil then
        if err ~= nil then msg.error(err) end
        return
    end
    local pos = get_smooth_osd_pos(raw_pos)
    local delay = get_delay_for_time(DELAYS, pos)

    local fontname = options.fontname
    local fontsize = tonumber(options.fontsize) or 30
    local alpha = string.format("%02X", (1 - tonumber(options.opacity)) * 255)
    local bold_flag = options.bold and "1" or "0"
    local style_prefix = string.format("{\\\\rDefault\\\\fn%s\\\\fs%d\\\\c&HFFFFFF&\\\\alpha&H%s\\\\bord%s\\\\shad%s\\\\b%s\\\\q2}",
        fontname, fontsize, alpha, options.outline, options.shadow, bold_flag)

    local width, height = 1920, 1080
    local ratio = (osd_height and osd_height > 0 and osd_width and osd_width > 0) and (osd_width / osd_height) or (16 / 9)
    if width / height < ratio then
        height = width / ratio
        fontsize = fontsize - ratio * 2
        style_prefix = string.format("{\\\\rDefault\\\\fn%s\\\\fs%d\\\\c&HFFFFFF&\\\\alpha&H%s\\\\bord%s\\\\shad%s\\\\b%s\\\\q2}",
            fontname, fontsize, alpha, options.outline, options.shadow, bold_flag)
    end

    local displayarea = height * (tonumber(options.displayarea) or 1.0)
    local speed_factor = scroll_speed_factor()
    local items, max_dur = ensure_osd_cache()
    local total = #items
    local ass_events = {}
    local out_n = 0

    if total > 0 then
        -- O(log N) 二分定位当前活跃时间窗口起点，彻底告别全表线性遍历与逐帧正则
        local min_start = pos - delay - (max_dur * speed_factor) - 0.5
        local lo, hi = 1, total
        while lo < hi do
            local mid = math.floor((lo + hi) * 0.5)
            if items[mid].s < min_start then
                lo = mid + 1
            else
                hi = mid
            end
        end
        local max_start = pos - delay
        for i = lo, total do
            local it = items[i]
            if it.s > max_start then
                break
            end
            if it.move then
                local dur = it.d * speed_factor
                local elapsed = pos - it.s - delay
                if elapsed >= 0 and elapsed <= dur then
                    local progress = elapsed / dur
                    local cy = it.y1 + it.dy * progress
                    if cy <= displayarea then
                        local cx = it.x1 + it.dx * progress
                        out_n = out_n + 1
                        ass_events[out_n] = string.format("%s{\\\\pos(%.2f,%.2f)\\\\an%d}%s",
                            style_prefix, cx, cy, it.an, it.txt)
                    end
                end
            else
                if pos <= it.e + delay and it.py and it.py <= displayarea then
                    out_n = out_n + 1
                    ass_events[out_n] = string.format("%s{\\\\an%d}%s",
                        style_prefix, it.an, it.txt)
                end
            end
        end
    end

    overlay.res_x = width
    overlay.res_y = height
    overlay.data = table.concat(ass_events, '\\n')
    overlay:update()
end

timer = mp.add_periodic_timer(INTERVAL, render, true)`,
    },
    {
      name: "display-fps 变更采用整数分频限幅 OSD 定时器",
      from: `mp.observe_property('display-fps', 'number', function(_, value)
    -- [lc-1351] 轨道模式下不重建 OSD 定时器，只需把副字幕重绘率同步到新刷新率
    if ass_track_active then
        sync_native_refresh()
        return
    end
    if filter_available then return end
    if value ~= nil and value > 0 then
        local interval = 1 / value
        if interval < 0.001 then interval = 0.001 end
        timer:kill()
        timer = mp.add_periodic_timer(interval, render, true)
        if ENABLED then
            timer:resume()
        end
    end
end)`,
      to: `mp.observe_property('display-fps', 'number', function(_, value)
    -- [lc-1351] 轨道模式下不重建 OSD 定时器，只需把副字幕重绘率同步到新刷新率
    if ass_track_active then
        sync_native_refresh()
        return
    end
    if filter_available then return end
    if value ~= nil and value > 0 then
        sync_osd_timer_rate(ENABLED and not pause)
    end
end)`,
    },
    {
      name: "secondary-sid 切换平滑启用分频 OSD 并在关闭次字幕后自动恢复原生 80Hz 轨道",
      from: `mp.observe_property('secondary-sid', 'native', function(_, value)
    if changing_secondary then return end
    if ass_track_active and ass_track_id
        and value ~= nil and not is_disabled_sid(value)
        and tostring(value) ~= tostring(ass_track_id) then
        local visibility = previous_secondary_visibility
        local ass_override = previous_secondary_ass_override
        unload_ass_track(false)
        ass_track_active = false
        set_secondary_property("secondary-sub-visibility", visibility)
        set_secondary_property("secondary-sub-ass-override", ass_override)
        clear_saved_secondary_state()
        if ENABLED and COMMENTS ~= nil then
            msg.verbose("[lc-1351] 检测到第二字幕占用，弹幕临时切换 OSD 兼容渲染")
            render()
            if not pause then
                timer:resume()
            end
            show_message("检测到第二字幕，弹幕已切换兼容渲染", 3)
        end
    end
end)`,
      to: `mp.observe_property('secondary-sid', 'native', function(_, value)
    if changing_secondary then return end
    if ass_track_active and ass_track_id
        and value ~= nil and not is_disabled_sid(value)
        and tostring(value) ~= tostring(ass_track_id) then
        local visibility = previous_secondary_visibility
        local ass_override = previous_secondary_ass_override
        unload_ass_track(false)
        ass_track_active = false
        set_secondary_property("secondary-sub-visibility", visibility)
        set_secondary_property("secondary-sub-ass-override", ass_override)
        clear_saved_secondary_state()
        osd_clock_raw = nil
        if ENABLED and COMMENTS ~= nil then
            msg.verbose("[lc-1351] 检测到第二字幕占用，弹幕临时切换高性能 OSD 兼容渲染")
            sync_osd_timer_rate(not pause)
            render()
            show_message("检测到第二字幕，弹幕已切换兼容渲染", 3)
        end
    elseif is_disabled_sid(value) and ENABLED and COMMENTS ~= nil
        and not ass_track_active and not ass_track_failed then
        -- 第二字幕关闭后自动无感回归原生高刷 ASS 副字幕轨
        mp.add_timeout(0.05, function()
            if ENABLED and COMMENTS ~= nil and not ass_track_active
                and not ass_track_failed and not has_external_secondary_subtitle() then
                if try_ass_track_path() then
                    msg.info("[lc-3159-osd-smooth] 第二字幕已关闭，弹幕自动恢复原生 ASS 副字幕轨")
                end
            end
        end)
    end
end)`,
    },
    {
      name: "on_unload 与 playback-restart 清理 OSD 外推时钟缓存",
      from: `mp.add_hook("on_unload", 50, function()
    COMMENTS, DELAY = nil, 0`,
      to: `mp.add_hook("on_unload", 50, function()
    COMMENTS, DELAY = nil, 0
    reset_osd_render_state()`,
    },
  ],
  "[lc-3159-osd-smooth]",
) && ok;

// 7) [lc-3161-osd-cache-pause] 网盘弱网缓冲（paused-for-cache=true）期间暂停 OSD 弹幕 80Hz 重绘与外推，
//    避免缓冲卡顿期间空转抢占主事件循环，缓冲结束后立刻重置墙钟锚点丝滑续跑
ok = patchFile(
  path.join("scripts", "uosc_danmaku", "modules", "render.lua"),
  [
    {
      name: "新增 cache_paused 状态与 is_osd_paused 助手",
      from: `local osd_clock_raw = nil
local osd_clock_wall = 0
local osd_clock_speed = 1

local function reset_osd_render_state()
    osd_cache_src = nil
    osd_cache_len = -1
    osd_cache_items = nil
    osd_cache_max_dur = 16.0
    osd_clock_raw = nil
    osd_clock_wall = 0
    osd_clock_speed = 1
end`,
      to: `-- [lc-3161-osd-cache-pause] 跟踪网盘缓冲暂停，缓冲期间冻结弹幕外推并暂停 OSD 定时器零空转
local cache_paused = false
local osd_clock_raw = nil
local osd_clock_wall = 0
local osd_clock_speed = 1

local function is_osd_paused()
    return pause or cache_paused
end

local function reset_osd_render_state()
    cache_paused = false
    osd_cache_src = nil
    osd_cache_len = -1
    osd_cache_items = nil
    osd_cache_max_dur = 16.0
    osd_clock_raw = nil
    osd_clock_wall = 0
    osd_clock_speed = 1
end`,
    },
    {
      name: "get_smooth_osd_pos 与 sync_osd_timer_rate 尊重缓冲暂停",
      from: `    if pause or osd_clock_raw == nil
        or math.abs(raw_pos - osd_clock_raw) > 0.0005`,
      to: `    if is_osd_paused() or osd_clock_raw == nil
        or math.abs(raw_pos - osd_clock_raw) > 0.0005`,
    },
    {
      name: "sync_osd_timer_rate 尊重缓冲暂停",
      from: `    if resume_if_active and ENABLED and not pause and COMMENTS ~= nil and not ass_track_active and not filter_available then`,
      to: `    if resume_if_active and ENABLED and not is_osd_paused() and COMMENTS ~= nil and not ass_track_active and not filter_available then`,
    },
    {
      name: "pause / paused-for-cache 联动暂停与恢复 OSD 定时器",
      from: `mp.observe_property('pause', 'bool', function(_, value)
    if value ~= nil then
        pause = value
    end
    -- [lc-1273] 滤镜路径下弹幕随 pts 冻结（暂停即静止，行为正确），无需停/启定时器
    -- [lc-1351] 轨道模式同理：0016 补丁的播放循环在暂停时自动冻结副字幕时钟
    if ENABLED and not filter_available and not ass_track_active then
        if pause then
            timer:kill()
        elseif COMMENTS ~= nil then
            timer:resume()
        end
    end
end)`,
      to: `local function sync_osd_pause_state()
    if ENABLED and not filter_available and not ass_track_active then
        if is_osd_paused() then
            osd_clock_raw = nil
            timer:kill()
        elseif COMMENTS ~= nil then
            osd_clock_raw = nil
            timer:resume()
        end
    end
end

mp.observe_property('pause', 'bool', function(_, value)
    if value ~= nil then
        pause = value
    end
    -- [lc-1273] 滤镜路径下弹幕随 pts 冻结（暂停即静止，行为正确），无需停/启定时器
    -- [lc-1351] 轨道模式同理：0016 补丁的播放循环在暂停时自动冻结副字幕时钟
    sync_osd_pause_state()
end)

mp.observe_property('paused-for-cache', 'bool', function(_, value)
    cache_paused = (value == true)
    sync_osd_pause_state()
end)`,
    },
    {
      name: "display-fps 与 secondary-sid 恢复 OSD 定时器尊重缓冲暂停",
      from: `        sync_osd_timer_rate(ENABLED and not pause)`,
      to: `        sync_osd_timer_rate(ENABLED and not is_osd_paused())`,
    },
    {
      name: "secondary-sid 切换 OSD 兼容路径尊重缓冲暂停",
      from: `            sync_osd_timer_rate(not pause)`,
      to: `            sync_osd_timer_rate(not is_osd_paused())`,
    },
  ],
  "[lc-3161-osd-cache-pause]",
) && ok;

if (!ok) {
  process.exit(1);
}
