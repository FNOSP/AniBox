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

// 8) [lc-3165-dual-osd-pll] 双字幕 OSD 兼容路径彻底平顺化 + 关次字幕瞬时恢复原生轨：
//    - 连续锁相单调墙钟（PLL）：替代每 41.7ms 硬重置回 raw_pos 的锯齿外推，帧内死区
//      恒定 1.00× 推进，超死区柔和纠偏（限幅 [0.92×, 1.08×]），严禁倒退/急刹/猛窜；
//    - 4K 高分屏智能整数分频（160→53.33Hz、144→48Hz、120→60Hz）+ 运行时动态过载降档
//      （持续高载自动退避至下一精确整数分频如 40Hz，缓解后平滑回升）+ 精简 ASS 载荷 +
//      同帧内容去重跳过冗余 overlay:update()，彻底消除 4K 下 15~67ms osd_render 慢帧；
//    - write_render_file() 增加内容签名缓存：关掉次字幕切回原生轨时 0ms 零阻塞复用已有
//      danmaku-render-*.ass（省去 ~270ms 的 46,000+ 行重写），并隔离保护 secondary-sub-scale/pos；
//    - 补齐 show_danmaku_func / fallback / playback-restart 的分频同步与时钟重置，消除漏网跳帧。
ok = patchFile(
  path.join("scripts", "uosc_danmaku", "modules", "render.lua"),
  [
    {
      name: "write_render_file 增加内容签名缓存，关次字幕切回原生轨零重建复用",
      from: `local function write_render_file()
    local _, height, fontsize = canvas_geometry()
    local displayarea = height * tonumber(options.displayarea)
    local alpha = string.format("%02X", (1 - tonumber(options.opacity)) * 255)
    local bold = options.bold and "1" or "0"
    -- [lc-1300] 描边直接用配置值（原版行为）；lc-1299 的「随字号同比缩放」随双重缩放一并移除
    local outline = tonumber(options.outline) or 1.0
    local shadow = tonumber(options.shadow) or 0.0
    local fontname = options.fontname`,
      to: `-- [lc-3165-dual-osd-pll] 缓存已落盘渲染 ASS 的完整内容签名，开关双字幕切回原生轨时零重建复用
local render_file_sig = nil

local function build_delays_sig()
    if type(DELAYS) ~= "table" or #DELAYS == 0 then return "" end
    local parts = {}
    for i = 1, #DELAYS do
        local d = DELAYS[i]
        if type(d) == "table" then
            parts[i] = tostring(d.start or d[1] or "") .. ":" .. tostring(d.delay or d[2] or "")
        else
            parts[i] = tostring(d)
        end
    end
    return table.concat(parts, ";")
end

local function write_render_file()
    local width, height, fontsize = canvas_geometry()
    local displayarea = height * tonumber(options.displayarea)
    local alpha = string.format("%02X", (1 - tonumber(options.opacity)) * 255)
    local bold = options.bold and "1" or "0"
    -- [lc-1300] 描边直接用配置值（原版行为）；lc-1299 的「随字号同比缩放」随双重缩放一并移除
    local outline = tonumber(options.outline) or 1.0
    local shadow = tonumber(options.shadow) or 0.0
    local fontname = options.fontname
    local speed_factor_sig = scroll_speed_factor()
    local out_path_sig = get_render_ass_path()
    local sig = table.concat({
        tostring(COMMENTS),
        tostring(COMMENTS and #COMMENTS or 0),
        build_delays_sig(),
        string.format("%.3f", speed_factor_sig),
        tostring(width), tostring(height), tostring(fontsize),
        string.format("%.2f", displayarea),
        alpha, bold, string.format("%.2f", outline), string.format("%.2f", shadow),
        tostring(fontname),
    }, "|")
    if render_file_sig == sig and file_exists(out_path_sig) then
        msg.verbose("[lc-3165-dual-osd-pll] 渲染 ASS 签名未变，零重建复用: " .. out_path_sig)
        return true, false
    end`,
    },
    {
      name: "write_render_file 写入成功后记录签名并返回已更新标记",
      from: `    msg.info(string.format("[lc-1273] 渲染 ASS 重建: %d/%d 条弹幕 → %s",
        count, COMMENTS and #COMMENTS or 0, out_path))
    return true`,
      to: `    render_file_sig = sig
    msg.info(string.format("[lc-1273] 渲染 ASS 重建: %d/%d 条弹幕 → %s",
        count, COMMENTS and #COMMENTS or 0, out_path))
    return true, true`,
    },
    {
      name: "前置声明 is_osd_paused / reset_osd_clock / sync_osd_timer_rate 供前文路径安全调用",
      from: `local timer

local function remove_danmaku_filter()`,
      to: `local timer
local is_osd_paused, reset_osd_clock, sync_osd_timer_rate

local function remove_danmaku_filter()`,
    },
    {
      name: "fallback_to_osd 同步分频并尊重缓冲暂停",
      from: `    filter_available = false
    render()
    if not pause then
        timer:resume()
    end`,
      to: `    filter_available = false
    sync_osd_timer_rate(not is_osd_paused())
    render()`,
    },
    {
      name: "保存并隔离还原 secondary-sub-scale 与 secondary-sub-pos，防双字幕缩放污染原生弹幕轨",
      from: `local previous_secondary_sid, previous_secondary_visibility
local previous_secondary_ass_override, previous_secondary_refresh
local previous_secondary_full_viewport`,
      to: `local previous_secondary_sid, previous_secondary_visibility
local previous_secondary_ass_override, previous_secondary_refresh
local previous_secondary_full_viewport
local previous_secondary_scale, previous_secondary_pos`,
    },
    {
      name: "clear_saved_secondary_state 同步清理 scale/pos 备份",
      from: `local function clear_saved_secondary_state()
    previous_secondary_sid = nil
    previous_secondary_visibility = nil
    previous_secondary_ass_override = nil
    previous_secondary_full_viewport = nil
    previous_secondary_refresh = nil
end`,
      to: `local function clear_saved_secondary_state()
    previous_secondary_sid = nil
    previous_secondary_visibility = nil
    previous_secondary_ass_override = nil
    previous_secondary_full_viewport = nil
    previous_secondary_refresh = nil
    previous_secondary_scale = nil
    previous_secondary_pos = nil
end`,
    },
    {
      name: "save_secondary_state 保存 secondary-sub-scale 与 secondary-sub-pos",
      from: `        previous_secondary_visibility = mp.get_property("secondary-sub-visibility", "yes")
        previous_secondary_ass_override = mp.get_property("secondary-sub-ass-override", "strip")
        if native_full_viewport_available then`,
      to: `        previous_secondary_visibility = mp.get_property("secondary-sub-visibility", "yes")
        previous_secondary_ass_override = mp.get_property("secondary-sub-ass-override", "strip")
        previous_secondary_scale = mp.get_property_number("secondary-sub-scale", 1.0)
        previous_secondary_pos = mp.get_property_number("secondary-sub-pos", 0)
        if native_full_viewport_available then`,
    },
    {
      name: "unload_ass_track 还原 secondary-sub-scale 与 secondary-sub-pos",
      from: `        if previous_secondary_sid ~= nil then
            set_secondary_property("secondary-sid", previous_secondary_sid, true)
            set_secondary_property("secondary-sub-visibility", previous_secondary_visibility)
            set_secondary_property("secondary-sub-ass-override", previous_secondary_ass_override)
        end`,
      to: `        if previous_secondary_sid ~= nil then
            set_secondary_property("secondary-sid", previous_secondary_sid, true)
            set_secondary_property("secondary-sub-visibility", previous_secondary_visibility)
            set_secondary_property("secondary-sub-ass-override", previous_secondary_ass_override)
            if previous_secondary_scale ~= nil then
                set_secondary_property("secondary-sub-scale", previous_secondary_scale, true)
            end
            if previous_secondary_pos ~= nil then
                set_secondary_property("secondary-sub-pos", previous_secondary_pos, true)
            end
        end`,
    },
    {
      name: "fallback_track_to_osd 同步分频并尊重缓冲暂停",
      from: `    render()
    if not pause then
        timer:resume()
    end
end

-- 尝试轨道路径：成功返回 true。`,
      to: `    sync_osd_timer_rate(not is_osd_paused())
    render()
end

-- 尝试轨道路径：成功返回 true。`,
    },
    {
      name: "try_ass_track_path 支持零重建复用、无缝切轨并重置 secondary-sub-scale/pos",
      from: `    if not write_render_file() then
        ass_track_failed = true
        return false
    end

    local track_path = get_render_ass_path()
    if ass_track_id and native_replace_available then
        local ok, result, err = pcall(mp.commandv, 'secondary-ass-replace', ass_track_id, track_path)
        if ok and result ~= false and not (result == nil and err) then
            ass_track_active = true
            ass_track_speed_factor = scroll_speed_factor()
            sync_native_viewport()
            return true
        end
        msg.warn("[lc-1351] 原位换轨失败，改走 sub-add: " .. tostring(err or result))
    end`,
      to: `    local wrote_ok, file_rebuilt = write_render_file()
    if not wrote_ok then
        ass_track_failed = true
        return false
    end

    local track_path = get_render_ass_path()
    if ass_track_id and ass_track_active and not file_rebuilt then
        sync_native_viewport()
        return true
    end
    if ass_track_id and native_replace_available then
        local ok, result, err = pcall(mp.commandv, 'secondary-ass-replace', ass_track_id, track_path)
        if ok and result ~= false and not (result == nil and err) then
            ass_track_active = true
            ass_track_speed_factor = scroll_speed_factor()
            sync_native_viewport()
            return true
        end
        msg.verbose("[lc-1351] 原位换轨不可用，改走 sub-add: " .. tostring(err or result))
    end
    -- 切回原生轨前先停掉 OSD 定时器，避免挂载期间继续向主循环堆叠 OSD 重绘
    if timer then timer:kill() end`,
    },
    {
      name: "try_ass_track_path 接管副字幕槽时将 scale=1/pos=0 归位并清空 OSD 残留态",
      from: `    set_secondary_property("secondary-sub-visibility", "yes")
    set_secondary_property("secondary-sub-ass-override", "no")
    set_secondary_property("secondary-sid", ass_track_id, true)
    sync_native_viewport()
    -- 轨道接管渲染：停掉 OSD 定时器并清掉残留 overlay
    timer:kill()
    overlay:remove()`,
      to: `    set_secondary_property("secondary-sub-visibility", "yes")
    set_secondary_property("secondary-sub-ass-override", "no")
    set_secondary_property("secondary-sub-scale", 1.0, true)
    set_secondary_property("secondary-sub-pos", 0, true)
    set_secondary_property("secondary-sid", ass_track_id, true)
    sync_native_viewport()
    -- 轨道接管渲染：停掉 OSD 定时器并清掉残留 overlay 与时钟状态
    if timer then timer:kill() end
    overlay:remove()
    reset_osd_clock()`,
    },
    {
      name: "重写 OSD 兼容路径为锁相单调墙钟 PLL + 4K 自适应整数分频 + 轻量 ASS 载荷 + 同帧去重",
      from: `-- [lc-3161-osd-cache-pause] 跟踪网盘缓冲暂停，缓冲期间冻结弹幕外推并暂停 OSD 定时器零空转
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
      to: `-- [lc-3161-osd-cache-pause] 跟踪网盘缓冲暂停，缓冲期间冻结弹幕外推并暂停 OSD 定时器零空转
-- [lc-3165-dual-osd-pll] 连续锁相单调墙钟 + 4K 自适应整数分频状态
local cache_paused = false
local osd_clock_raw = nil
local osd_clock_wall = 0
local osd_clock_speed = 1
local osd_smooth_pos = nil
local osd_smooth_wall = 0
local osd_raw_step = 0.042
local osd_last_payload = nil
local osd_style_cache_key = nil
local osd_style_cache_val = nil
local osd_load_tier = 0
local osd_slow_streak = 0
local osd_fast_streak = 0
local osd_active_interval = INTERVAL
local osd_last_tick_wall = 0

is_osd_paused = function()
    return pause or cache_paused
end

reset_osd_clock = function()
    osd_clock_raw = nil
    osd_clock_wall = 0
    osd_clock_speed = 1
    osd_smooth_pos = nil
    osd_smooth_wall = 0
    osd_last_payload = nil
    osd_last_tick_wall = 0
    osd_slow_streak = 0
    osd_fast_streak = 0
end

local function reset_osd_render_state()
    cache_paused = false
    osd_cache_src = nil
    osd_cache_len = -1
    osd_cache_items = nil
    osd_cache_max_dur = 16.0
    osd_raw_step = 0.042
    osd_load_tier = 0
    osd_style_cache_key = nil
    osd_style_cache_val = nil
    render_file_sig = nil
    reset_osd_clock()
end`,
    },
    {
      name: "用锁相单调墙钟 PLL 与 4K 自适应分频替换 get_smooth_osd_pos / get_osd_timer_interval / render",
      from: `local function get_smooth_osd_pos(raw_pos)
    local now = (mp.get_time and mp.get_time()) or 0
    local sp = tonumber(mp.get_property_number("speed") or 1) or 1
    if sp <= 0 then sp = 1 end
    if is_osd_paused() or osd_clock_raw == nil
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
    if resume_if_active and ENABLED and not is_osd_paused() and COMMENTS ~= nil and not ass_track_active and not filter_available then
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
end`,
      to: `-- [lc-3165-dual-osd-pll] 连续锁相单调墙钟（PLL）：
--   24fps 片源的 time-pos 每 41.7ms 阶梯跳变一次；旧实现每逢 raw_pos 变化就硬重置，
--   在 80Hz 下必然产生 0.33× 急刹与 1.34×~16× 猛窜。新算法以墙钟连续推进，在正常
--   帧内相位死区 [−8ms, +1.45×frame_step] 内恒定 1.00× 推进，仅超死区做 [0.92×, 1.08×]
--   柔和速率微调（严格单调不倒退），仅真正 seek / 暂停恢复（偏差 >0.35s）才硬对齐。
local function get_smooth_osd_pos(raw_pos)
    local now = (mp.get_time and mp.get_time()) or 0
    local sp = tonumber(mp.get_property_number("speed") or 1) or 1
    if sp <= 0 then sp = 1 end

    if is_osd_paused() or osd_smooth_pos == nil
        or math.abs(sp - osd_clock_speed) > 0.001
        or now < osd_smooth_wall then
        osd_clock_raw = raw_pos
        osd_clock_wall = now
        osd_clock_speed = sp
        osd_smooth_pos = raw_pos
        osd_smooth_wall = now
        return raw_pos
    end

    if osd_clock_raw ~= nil then
        local raw_delta = raw_pos - osd_clock_raw
        if raw_delta > 0.008 and raw_delta < 0.095 then
            local frame_est = raw_delta / sp
            if frame_est >= 0.014 and frame_est <= 0.085 then
                osd_raw_step = osd_raw_step * 0.8 + frame_est * 0.2
            end
        end
        if math.abs(raw_delta) > 0.0005 then
            osd_clock_raw = raw_pos
            osd_clock_wall = now
        end
    else
        osd_clock_raw = raw_pos
        osd_clock_wall = now
    end

    local dt = now - osd_smooth_wall
    if dt < 0 then dt = 0 end
    if dt > 0.08 then dt = 0.08 end
    osd_smooth_wall = now

    local nominal_step = dt * sp
    local pred = osd_smooth_pos + nominal_step
    local err = pred - raw_pos
    local hard_threshold = math.max(0.35, 0.35 * sp)

    if math.abs(err) > hard_threshold then
        -- 明确 seek / 切段：直接硬对齐
        osd_smooth_pos = raw_pos
        return raw_pos
    end

    local win_lo = -0.008 * sp
    local win_hi = math.max(0.058, osd_raw_step * 1.45) * sp
    local next_pos = pred
    if err < win_lo then
        -- 轻度落后媒体时钟：柔和加速追赶，最大限幅 1.08×，绝不猛窜
        local catch = math.min((win_lo - err) * 0.18, nominal_step * 0.08)
        next_pos = pred + catch
    elseif err > win_hi then
        -- 轻度超前媒体时钟：柔和减速收敛，最小保持 0.92×，严格单调绝不倒退/急刹
        local brake = math.min((err - win_hi) * 0.18, nominal_step * 0.08)
        next_pos = pred - brake
    end
    if next_pos < osd_smooth_pos then
        next_pos = osd_smooth_pos
    end
    osd_smooth_pos = next_pos
    return next_pos
end

local function get_osd_timer_interval()
    local display_fps = mp.get_property_number("display-fps")
    local is_4k = (osd_height and osd_height >= 1800) or (osd_width and osd_width >= 3200)
    -- 4K 高分屏下 osd/libass 软光栅 50+ 条弹幕与 8 层着色器并发时 80Hz(12.5ms) 易爆帧；
    -- 4K 默认严格整数分频上限 60.5Hz（160→53.33Hz、144→48Hz、120→60Hz），遇高载自动降一档整数分频
    local ceiling = is_4k and 60.5 or 80.5
    if not display_fps or display_fps <= 0 then
        local base_hz = is_4k and 48 or 60
        if osd_load_tier > 0 then base_hz = math.max(30, base_hz - osd_load_tier * 12) end
        return 1 / base_hz
    end
    local base_div = math.max(1, math.ceil(display_fps / ceiling - 0.001))
    local max_div = math.max(base_div, math.floor(display_fps / 29.5))
    local divisor = math.min(max_div, base_div + osd_load_tier)
    local hz = display_fps / divisor
    local interval = 1 / math.max(1, hz)
    if interval < 0.008 then interval = 0.008 end
    return interval
end

local function render_tick()
    return render(nil, true)
end

sync_osd_timer_rate = function(resume_if_active)
    local interval = get_osd_timer_interval()
    osd_active_interval = interval
    if timer then timer:kill() end
    timer = mp.add_periodic_timer(interval, render_tick, true)
    if resume_if_active and ENABLED and not is_osd_paused() and COMMENTS ~= nil and not ass_track_active and not filter_available then
        timer:resume()
    end
end

local function get_osd_style_prefix(fontname, fontsize, alpha, outline, shadow, bold)
    local key = string.format("%s|%d|%s|%s|%s|%s",
        tostring(fontname), fontsize, alpha, tostring(outline), tostring(shadow), bold and "1" or "0")
    if osd_style_cache_key == key and osd_style_cache_val then
        return osd_style_cache_val
    end
    local parts = { "\\\\fn" .. tostring(fontname), "\\\\fs" .. tostring(fontsize), "\\\\c&HFFFFFF&", "\\\\q2" }
    if alpha ~= "00" then parts[#parts + 1] = "\\\\alpha&H" .. alpha end
    if tonumber(outline) then parts[#parts + 1] = "\\\\bord" .. tostring(outline) end
    local sh = tonumber(shadow) or 0
    if sh > 0 then parts[#parts + 1] = "\\\\shad" .. tostring(shadow) else parts[#parts + 1] = "\\\\shad0" end
    if bold then parts[#parts + 1] = "\\\\b1" end
    osd_style_cache_key = key
    osd_style_cache_val = "{" .. table.concat(parts) .. "}"
    return osd_style_cache_val
end

function render(pos_arg, from_timer)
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
    local tick_now = (mp.get_time and mp.get_time()) or 0
    local tick_dt = (osd_last_tick_wall > 0 and tick_now >= osd_last_tick_wall)
        and (tick_now - osd_last_tick_wall) or 0
    osd_last_tick_wall = tick_now

    local pos = get_smooth_osd_pos(raw_pos)
    local delay = get_delay_for_time(DELAYS, pos)

    local fontname = options.fontname
    local fontsize = tonumber(options.fontsize) or 30
    local alpha = string.format("%02X", (1 - tonumber(options.opacity)) * 255)

    local width, height = 1920, 1080
    local ratio = (osd_height and osd_height > 0 and osd_width and osd_width > 0) and (osd_width / osd_height) or (16 / 9)
    if width / height < ratio then
        height = width / ratio
        fontsize = fontsize - ratio * 2
    end
    local style_prefix = get_osd_style_prefix(fontname, math.floor(fontsize), alpha, options.outline, options.shadow, options.bold)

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
                        ass_events[out_n] = string.format("%s{\\\\pos(%.1f,%.1f)\\\\an%d}%s",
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

    local payload = table.concat(ass_events, '\\n')
    if (not from_timer) or payload ~= osd_last_payload or overlay.res_x ~= width or overlay.res_y ~= height then
        osd_last_payload = payload
        overlay.res_x = width
        overlay.res_y = height
        overlay.data = payload
        overlay:update()
    end

    -- 4K 高密度弹幕动态过载自适配：连续拖慢时降一档精确整数分频防止主线程队列雪崩
    if not is_osd_paused() and tick_dt > 0 and osd_active_interval > 0 then
        if tick_dt > osd_active_interval * 1.45 and out_n >= 24 then
            osd_slow_streak = osd_slow_streak + 1
            osd_fast_streak = 0
            if osd_slow_streak >= 6 and osd_load_tier < 2 then
                osd_load_tier = osd_load_tier + 1
                osd_slow_streak = 0
                sync_osd_timer_rate(true)
            end
        elseif osd_load_tier > 0 and tick_dt < osd_active_interval * 1.15 then
            osd_fast_streak = osd_fast_streak + 1
            osd_slow_streak = 0
            if osd_fast_streak >= 45 then
                osd_load_tier = osd_load_tier - 1
                osd_fast_streak = 0
                sync_osd_timer_rate(true)
            end
        else
            osd_slow_streak = 0
        end
    end
end`,
    },
    {
      name: "show_danmaku_func 走 OSD 路径时同步整数分频并尊重缓冲暂停",
      from: `    -- ===== OSD 渲染路径（lc-1301 起为默认，原版行为）=====
    render()
    if not pause then
        timer:resume()
    end`,
      to: `    -- ===== OSD 渲染路径（lc-1301 起为默认，原版行为）=====
    reset_osd_clock()
    sync_osd_timer_rate(not is_osd_paused())
    render()`,
    },
    {
      name: "osd-height 变化时在 OSD 兼容模式下自动重算 4K/2K 整数分频",
      from: `mp.observe_property('osd-width', 'number', function(_, value) osd_width = value or osd_width end)
mp.observe_property('osd-height', 'number', function(_, value) osd_height = value or osd_height end)`,
      to: `mp.observe_property('osd-width', 'number', function(_, value) osd_width = value or osd_width end)
mp.observe_property('osd-height', 'number', function(_, value)
    local prev_4k = (osd_height and osd_height >= 1800)
    osd_height = value or osd_height
    local now_4k = (osd_height and osd_height >= 1800)
    if prev_4k ~= now_4k and ENABLED and COMMENTS ~= nil and not ass_track_active and not filter_available then
        osd_load_tier = 0
        sync_osd_timer_rate(not is_osd_paused())
    end
end)`,
    },
    {
      name: "sync_osd_pause_state 使用 reset_osd_clock",
      from: `local function sync_osd_pause_state()
    if ENABLED and not filter_available and not ass_track_active then
        if is_osd_paused() then
            osd_clock_raw = nil
            timer:kill()
        elseif COMMENTS ~= nil then
            osd_clock_raw = nil
            timer:resume()
        end
    end
end`,
      to: `local function sync_osd_pause_state()
    if ENABLED and not filter_available and not ass_track_active then
        if is_osd_paused() then
            reset_osd_clock()
            timer:kill()
        elseif COMMENTS ~= nil then
            reset_osd_clock()
            timer:resume()
        end
    end
end`,
    },
    {
      name: "secondary-sid 切出到 OSD 时用 reset_osd_clock 并重置 load_tier",
      from: `        clear_saved_secondary_state()
        osd_clock_raw = nil
        if ENABLED and COMMENTS ~= nil then`,
      to: `        clear_saved_secondary_state()
        osd_load_tier = 0
        reset_osd_clock()
        if ENABLED and COMMENTS ~= nil then`,
    },
    {
      name: "playback-restart 重置锁相时钟避免 seek 后外推错位",
      from: `mp.register_event('playback-restart', function(event)
    if event.error then
        return msg.error(event.error)
    end
    if ENABLED and COMMENTS ~= nil then
        render()
    end
end)`,
      to: `mp.register_event('playback-restart', function(event)
    if event.error then
        return msg.error(event.error)
    end
    reset_osd_clock()
    if ENABLED and COMMENTS ~= nil then
        render()
    end
end)`,
    },
  ],
  "[lc-3165-dual-osd-pll]",
) && ok;

if (!ok) {
  process.exit(1);
}
