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

function patchFile(relPath, edits) {
  const target = path.join(PC, relPath);
  if (!fs.existsSync(target)) {
    console.warn(`[patch-danmaku-smooth] 目标不存在，跳过：${relPath}`);
    return true;
  }
  let text = fs.readFileSync(target, "utf8");
  if (text.includes(MARKER)) {
    console.log(`[patch-danmaku-smooth] ${relPath} 已含 ${MARKER}，跳过`);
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
  console.log(`[patch-danmaku-smooth] 已修复：${relPath}（${edits.length} 处，${MARKER}）`);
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

if (!ok) {
  process.exit(1);
}
