#!/usr/bin/env node
/**
 * tools/patch-modernz-osc-guard.mjs
 *
 * 构建期幂等补丁：根治桌面端 MPV 播放时「呼不出弹幕/返回按键」「无导航条、连关闭窗口的 ✗ 都没有」
 * 以及关联的弹幕菜单路由、右键菜单锁死 OSC 与多版本解析崩溃缺陷（lc-3170-osc-guard）。
 *
 * 修复清单（严格零新增 modernz.lua 顶层 local，避免触碰 LuaJIT 200 local 上限）：
 *   1. scripts/modernz.lua：
 *      - [致命主因] 修复 anibox_media_versions() 误写 `pcall(mp.utils.parse_json, raw)`：
 *        modernz.lua 内 `mp.utils` 为 nil，评估参数即抛 FATAL Lua Error 导致 mpv 直接销毁
 *        modernz 整脚本（所有多版本综艺/动漫/剧集起播 ~1s 后顶栏返回/关闭 ✗ 与底栏导航条/弹幕全灭）；
 *        同时改用 `mp.get_property_native("user-data/anibox/versions")` + `utils.parse_json` 正确解析多版本列表；
 *      - 入口皮肤门控支持命令行 `--script-opts-append=anibox_skin=clear` 优先兜底，避免只读目录或旧 conf 失效；
 *      - set_virt_mouse_area 除零保护（osd_dimensions=0x0 时不传 NaN/Inf 给 mp.set_mouse_area）；
 *      - update_tracklist / chapter-list 排序 / get_chapter / make_escaped_title / speed / playlist_count /
 *        seekbar markerF / detail expand-path 全链路空值与除零防护；
 *      - prepare_elements 重建前清空 skin_by_name 防残留幽灵 hitbox 并删除重复定义的 elem_compare；
 *      - osc_init 内 danmaku-switch 观察器加 once 守卫防泄漏，livemarkers duration 变化加 ≥1s 节流防重建风暴；
 *      - file-loaded 在 is_image 状态切换时触发 request_init()；
 *      - render() 中对 osc_init() 与 render_elements() 做 pcall 异常隔离，确保极端片源下永不杀死 modernz 脚本。
 *   2. scripts/uosc/lib/menus.lua：
 *      - open_anibox_versions_menu 改用 get_property_native + pcall(utils.parse_json) 兼容字符串/数组。
 *   3. scripts/uosc_danmaku/modules/menu.lua：
 *      - skin_menu_close_target / skin_emit_menu / skin_menu_target 补齐 `clear` 皮肤与命令行 `anibox_skin` 判定，
 *        修复 clear 皮肤下弹幕菜单被错误发给已禁用 uosc 的问题。
 *   4. scripts/menu/menu.lua：
 *      - set_osc_visibility 防止重入覆盖 saved_modernz_visibility 为 "never"；
 *      - show() 用 pcall 保护 render()，异常时立刻恢复 OSC 与 osd-level 防止永久锁死隐藏态。
 */
import fs from "node:fs";
import path from "node:path";
import url from "node:url";

const root = path.resolve(path.dirname(url.fileURLToPath(import.meta.url)), "..");
const PC = path.join(root, "third_party", "fntv-mpv", "portable_config");

if (!fs.existsSync(PC)) {
  console.log(`[patch-modernz-osc-guard] ${PC} 不存在（配置包未就位），跳过`);
  process.exit(0);
}

function patchFile(relPath, marker, edits) {
  const target = path.join(PC, relPath);
  if (!fs.existsSync(target)) {
    console.error(`[patch-modernz-osc-guard] 目标不存在：${target}`);
    return false;
  }
  let text = fs.readFileSync(target, "utf8");
  if (text.includes(marker)) {
    console.log(`[patch-modernz-osc-guard] ${relPath} 已含 ${marker}，跳过`);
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
          console.error(`[patch-modernz-osc-guard] ${relPath} 靶串不唯一（${e.name}）`);
          return false;
        }
        matched = { idx, len: from.length };
        break;
      }
    }
    if (!matched) {
      if (e.optional) {
        console.log(`[patch-modernz-osc-guard] ${relPath} 可选靶串未命中（${e.name}），跳过`);
        continue;
      }
      console.error(`[patch-modernz-osc-guard] ${relPath} 找不到靶串（${e.name}）`);
      return false;
    }
    text = text.slice(0, matched.idx) + fix(e.to) + text.slice(matched.idx + matched.len);
  }
  fs.writeFileSync(target, text, "utf8");
  console.log(`[patch-modernz-osc-guard] 已更新：${relPath}（${edits.length} 处，${marker}）`);
  return true;
}

let ok = true;

// ── 1. scripts/modernz.lua（严格零新增顶层 local！）──────────────────────────
ok = patchFile("scripts/modernz.lua", "lc-3170-osc-guard", [
  {
    name: "modernz 入口皮肤门控支持命令行 anibox_skin 优先兜底",
    from: `do
    local mp = require "mp"
    local want = "uosc"
    local f = io.open(mp.find_config_file("script-opts/anibox_skin.conf") or "", "r")
    if f then
        for line in f:lines() do
            local v = line:match("^%s*skin%s*=%s*(%S+)")
            if v then want = v end
        end
        f:close()
    end
    if want ~= "glass" and want ~= "clear" then return end
    -- [lc-2182] 透明悬浮：与液态玻璃唯一的区别是「液体玻璃底板」不画 —— 底栏面板
    -- 与顶部窗口控制/标题胶囊无底板（模糊 rect 同步排除）；菜单/tooltip/缩略图等
    -- 弹窗玻璃、图标、文字、动画全部与液态玻璃逐项相同（用户明确要求弹窗不变）。
    MODERNZ_SKIN_CLEAR = want == "clear"
end`,
    to: `-- [lc-3170-osc-guard] 入口皮肤门控：优先读命令行 --script-opts-append=anibox_skin=...，其次读 anibox_skin.conf
do
    local mp = require "mp"
    local want = mp.get_opt("anibox_skin")
    if not want or want == "" then
        want = "uosc"
        local f = io.open(mp.find_config_file("script-opts/anibox_skin.conf") or "", "r")
        if f then
            for line in f:lines() do
                local v = line:match("^%s*skin%s*=%s*(%S+)")
                if v then want = v end
            end
            f:close()
        end
    end
    if want ~= "glass" and want ~= "clear" then return end
    -- [lc-2182] 透明悬浮：与液态玻璃唯一的区别是「液体玻璃底板」不画 —— 底栏面板
    -- 与顶部窗口控制/标题胶囊无底板（模糊 rect 同步排除）；菜单/tooltip/缩略图等
    -- 弹窗玻璃、图标、文字、动画全部与液态玻璃逐项相同（用户明确要求弹窗不变）。
    MODERNZ_SKIN_CLEAR = want == "clear"
end`,
  },
  {
    name: "modernz set_virt_mouse_area 除零保护（避免 0x0 窗口下传 NaN/Inf）",
    from: `local function set_virt_mouse_area(x0, y0, x1, y1, name)
    local sx, sy = get_virt_scale_factor()
    mp.set_mouse_area(x0 / sx, y0 / sy, x1 / sx, y1 / sy, name)
end`,
    to: `local function set_virt_mouse_area(x0, y0, x1, y1, name)
    local sx, sy = get_virt_scale_factor()
    if sx == 0 or sy == 0 then return end
    mp.set_mouse_area(x0 / sx, y0 / sy, x1 / sx, y1 / sy, name)
end`,
  },
  {
    name: "modernz 修复 anibox_media_versions 的 mp.utils 空引用致命崩溃并正确解码 native user-data",
    optional: true,
    from: `function anibox_media_versions()
    local raw = mp.get_property("user-data/anibox/versions")
    if not raw or raw == "" or raw == '""' then return {} end
    local ok, parsed = pcall(mp.utils.parse_json, raw)
    if not ok or type(parsed) ~= "table" then return {} end
    local list = {}
    for _, v in ipairs(parsed) do
        if type(v) == "table" and type(v.guid) == "string" and v.guid ~= "" then
            list[#list + 1] = v
        end
    end
    return list
end

function anibox_current_version()
    local raw = mp.get_property("user-data/anibox/version")
    if not raw then return "" end
    return raw:gsub('"', ''):match("^%s*(.-)%s*$") or ""
end`,
    to: `function anibox_media_versions()
    -- [lc-3170-osc-guard] 修复原 pcall(mp.utils.parse_json, raw)：本脚本只加载了 local utils，
    -- mp.utils 为 nil，求值即抛 FATAL Lua Error 导致 mpv 销毁整个 modernz（多版本综艺/动漫全无导航条与关闭 ✗）。
    -- 同时使用 get_property_native 读取 user-data，兼容原生数组、JSON 串与二次编码串。
    local raw = mp.get_property_native("user-data/anibox/versions")
    if raw == nil then return {} end
    local parsed = raw
    if type(parsed) == "string" then
        if parsed == "" or parsed == '""' then return {} end
        local ok_p, decoded = pcall(utils.parse_json, parsed)
        if not ok_p then return {} end
        if type(decoded) == "string" then
            local ok_p2, decoded2 = pcall(utils.parse_json, decoded)
            if ok_p2 then decoded = decoded2 end
        end
        parsed = decoded
    end
    if type(parsed) ~= "table" then return {} end
    local list = {}
    for _, v in ipairs(parsed) do
        if type(v) == "table" and type(v.guid) == "string" and v.guid ~= "" then
            list[#list + 1] = v
        end
    end
    return list
end

function anibox_current_version()
    local raw = mp.get_property_native("user-data/anibox/version")
    if raw == nil then return "" end
    return tostring(raw):gsub('"', ''):match("^%s*(.-)%s*$") or ""
end`,
  },
  {
    name: "modernz update_tracklist 防 nil",
    from: `local function update_tracklist(_, track_list)
    state.audio_track_count = 0
    state.sub_track_count = 0

    for _, track in pairs(track_list) do`,
    to: `local function update_tracklist(_, track_list)
    state.audio_track_count = 0
    state.sub_track_count = 0

    for _, track in pairs(track_list or {}) do`,
  },
  {
    name: "modernz prepare_elements 清空 skin_by_name 并去重 elem_compare",
    from: `    elements_sorted = {}
    local seen = {}
    for _, element in pairs(elements) do
        if not seen[element] and element.layout ~= nil and element.visible then
            seen[element] = true
            table.insert(elements_sorted, element)
        end
    end
    local function elem_compare(a, b)
        local la = a.layout and a.layout.layer
        local lb = b.layout and b.layout.layer
        if type(la) ~= "number" or type(lb) ~= "number" then
            mp.msg.error(string.format("[anibox-skin] layer? %s=%s %s=%s",
                tostring(a.name), type(la), tostring(b.name), type(lb)))
            return false
        end
        return la < lb
    end
    table.sort(elements_sorted, elem_compare)
    for _, element in ipairs(elements_sorted) do
        if element.name then skin_by_name[element.name] = element end
    end

    local function elem_compare (a, b)
        -- [anibox] 防御：layer 非数字时排序不再整脚本崩掉（并打出是哪个控件）
        local la = a.layout and a.layout.layer
        local lb = b.layout and b.layout.layer
        if type(la) ~= "number" or type(lb) ~= "number" then
            mp.msg.error(string.format("[anibox-skin] layer? %s=%s %s=%s",
                tostring(a.name), type(la), tostring(b.name), type(lb)))
            return false
        end
        return la < lb
    end`,
    to: `    elements_sorted = {}
    skin_by_name = {}
    local seen = {}
    for _, element in pairs(elements) do
        if not seen[element] and element.layout ~= nil and element.visible then
            seen[element] = true
            table.insert(elements_sorted, element)
        end
    end
    local function elem_compare(a, b)
        local la = a.layout and a.layout.layer
        local lb = b.layout and b.layout.layer
        if type(la) ~= "number" or type(lb) ~= "number" then
            mp.msg.error(string.format("[anibox-skin] layer? %s=%s %s=%s",
                tostring(a.name), type(la), tostring(b.name), type(lb)))
            return false
        end
        return la < lb
    end
    table.sort(elements_sorted, elem_compare)
    for _, element in ipairs(elements_sorted) do
        if element.name then skin_by_name[element.name] = element end
    end`,
  },
  {
    name: "modernz get_chapter 防 nil/NaN 时间比较崩溃",
    from: `local function get_chapter(possec)
    local cl = state.chapter_list  -- sorted, get latest before possec, if any

    for n=#cl,1,-1 do
        if possec >= cl[n].time then
            return cl[n]
        end
    end
end`,
    to: `local function get_chapter(possec)
    local cl = state.chapter_list  -- sorted, get latest before possec, if any
    if type(cl) ~= "table" or type(possec) ~= "number" then return nil end

    for n=#cl,1,-1 do
        local ct = cl[n] and cl[n].time
        if type(ct) == "number" and ct == ct and possec >= ct then
            return cl[n]
        end
    end
end`,
  },
  {
    name: "modernz skin_menu_hover 安全读取 elements[hit_name]",
    from: `    if hit_name ~= skin_last_hit_logged then
        local hb = hit_name and elements[hit_name].hitbox
        mp.msg.error(string.format(
            "[anibox-skin] hover hit=%s mouse=%d,%d box=%s vis=%s glass=%s osc=%s",
            tostring(hit_name), mx or -1, my or -1,
            hb and string.format("%d,%d %dx%d", hb.x1, hb.y1, hb.x2 - hb.x1, hb.y2 - hb.y1) or "nil",
            tostring(hit_name and elements[hit_name].visible),
            tostring(state.glass_ui), tostring(state.osc_visible)))
        skin_last_hit_logged = hit_name
    end`,
    to: `    if hit_name ~= skin_last_hit_logged then
        local hit_el = hit_name and elements[hit_name]
        local hb = hit_el and hit_el.hitbox
        mp.msg.error(string.format(
            "[anibox-skin] hover hit=%s mouse=%d,%d box=%s vis=%s glass=%s osc=%s",
            tostring(hit_name), mx or -1, my or -1,
            hb and string.format("%d,%d %dx%d", hb.x1, hb.y1, hb.x2 - hb.x1, hb.y2 - hb.y1) or "nil",
            tostring(hit_el and hit_el.visible),
            tostring(state.glass_ui), tostring(state.osc_visible)))
        skin_last_hit_logged = hit_name
    end`,
  },
  {
    name: "modernz detail 菜单 expand-path 判空防崩溃",
    from: `                for p in chain:gmatch("[^;]+") do
                    if not mp.command_native({"expand-path", p}):find(cache_prefix, 1, true) then n = n + 1 end
                end`,
    to: `                for p in chain:gmatch("[^;]+") do
                    local ep = mp.command_native({"expand-path", p}) or ""
                    if cache_prefix == "" or not ep:find(cache_prefix, 1, true) then n = n + 1 end
                end`,
  },
  {
    name: "modernz layouts[default] playlist_count 空值保护",
    from: `    local audio_track = state.audio_track_count > 0
    local subtitle_track = state.sub_track_count > 0
    local have_pl = state.playlist_count > 1`,
    to: `    local audio_track = (state.audio_track_count or 0) > 0
    local subtitle_track = (state.sub_track_count or 0) > 0
    local have_pl = (state.playlist_count or 0) > 1`,
  },
  {
    name: "modernz layouts[glass-image] playlist_count 空值保护",
    from: `    local btn, gap, pad, bar_h = 36, 4, 10, 56
    local have_pl = state.playlist_count > 1`,
    to: `    local btn, gap, pad, bar_h = 36, 4, 10, 56
    local have_pl = (state.playlist_count or 0) > 1`,
  },
  {
    name: "modernz osc_init playlist_count/pos 与 make_escaped_title 防 nil",
    from: `    -- some often needed stuff
    local pl_count = state.playlist_count
    local have_pl = pl_count > 1
    local pl_pos = state.playlist_pos_1
    local have_ch = #state.chapter_list > 0
    local loop = mp.get_property("loop-playlist", "no")

    -- titles are redrawn every frame but rarely change: expand them at most every
    -- half second and escape each distinct text once (both are round trips to mpv)
    local title_cache = {}
    local function make_escaped_title(source)
        local now = mp.get_time()
        local c = title_cache[source or ""]
        if c and now - c.t < 0.5 then return c.text end
        local title = mp.command_native({"expand-text", source})
        title = title:gsub("\\n", " ")
        local text = c and c.raw == title and c.text or (title ~= "" and mp.command_native({"escape-ass", title}) or "mpv")`,
    to: `    -- some often needed stuff
    local pl_count = state.playlist_count or 0
    local have_pl = pl_count > 1
    local pl_pos = state.playlist_pos_1 or 0
    local have_ch = type(state.chapter_list) == "table" and #state.chapter_list > 0
    local loop = mp.get_property("loop-playlist", "no")

    -- titles are redrawn every frame but rarely change: expand them at most every
    -- half second and escape each distinct text once (both are round trips to mpv)
    local title_cache = {}
    local function make_escaped_title(source)
        local now = mp.get_time()
        local c = title_cache[source or ""]
        if c and now - c.t < 0.5 then return c.text end
        local title = (source and source ~= "") and mp.command_native({"expand-text", source}) or ""
        if type(title) ~= "string" then title = "" end
        title = title:gsub("\\n", " ")
        local text = c and c.raw == title and c.text or (title ~= "" and (mp.command_native({"escape-ass", title}) or title) or "mpv")`,
  },
  {
    name: "modernz danmaku-switch 观察器加 once 保护防随 osc_init 累积泄漏",
    from: `    mp.observe_property("user-data/uosc_danmaku/danmaku-switch", "bool", function(_, val)
        if val ~= nil then state.danmaku_on = val end
    end)`,
    to: `    if not anibox_danmaku_observed then
        anibox_danmaku_observed = true
        mp.observe_property("user-data/uosc_danmaku/danmaku-switch", "bool", function(_, val)
            if val ~= nil then state.danmaku_on = val end
        end)
    end`,
  },
  {
    name: "modernz speed tooltipF 防 state.speed 为 nil",
    from: `    ne.tooltipF = function()
        return "倍速 " .. string.format(state.speed % 1 == 0 and "%.1f×" or "%g×", state.speed or 1)
    end`,
    to: `    ne.tooltipF = function()
        local sp = state.speed or 1
        return "倍速 " .. string.format(sp % 1 == 0 and "%.1f×" or "%g×", sp)
    end`,
  },
  {
    name: "modernz seekbar.slider.markerF 防 duration==0 除零与 nil chapter time",
    from: `    ne.slider.markerF = function ()
        if state.duration then
            local chapters = state.chapter_list
            local markers = {}
            for n = 1, #chapters do
                markers[n] = (chapters[n].time / state.duration * 100)
            end
            return markers
        else
            return {}
        end
    end`,
    to: `    ne.slider.markerF = function ()
        if state.duration and state.duration > 0 and type(state.chapter_list) == "table" then
            local chapters = state.chapter_list
            local markers = {}
            for n = 1, #chapters do
                local ct = chapters[n] and chapters[n].time
                if type(ct) == "number" and ct == ct then
                    markers[#markers + 1] = (ct / state.duration * 100)
                end
            end
            return markers
        else
            return {}
        end
    end`,
  },
  {
    name: "modernz render() 中 osc_init 与 render_elements 加 pcall 异常隔离防止销毁整个脚本",
    from: `    elseif state.initREQ then
        osc_init()
        state.initREQ = false

        -- store initial mouse position`,
    to: `    elseif state.initREQ then
        state.initREQ = false
        local ok_init, err_init = pcall(osc_init)
        if not ok_init then
            msg.error("[modernz] osc_init 异常（已隔离防控件消失）: " .. tostring(err_init))
        end

        -- store initial mouse position`,
  },
  {
    name: "modernz render_elements 与 anibox_quality_rebuild 加 pcall 隔离",
    from: `    if state.osc_visible or state.wc_visible then
        render_elements(ass, state.osc_visible, state.wc_visible)
    end`,
    to: `    if state.osc_visible or state.wc_visible then
        local ok_ren, err_ren = pcall(render_elements, ass, state.osc_visible, state.wc_visible)
        if not ok_ren then
            msg.error("[modernz] render_elements 异常（已隔离）: " .. tostring(err_ren))
        end
    end`,
  },
  {
    name: "modernz anibox_quality_rebuild 异常隔离防止属性回调杀死脚本",
    optional: true,
    from: `        local function anibox_quality_rebuild()
            osc_init()
            request_tick()
        end`,
    to: `        local function anibox_quality_rebuild()
            local ok_q, err_q = pcall(osc_init)
            if not ok_q then
                msg.error("[modernz] quality/version 重建异常（已隔离）: " .. tostring(err_q))
            end
            request_tick()
        end`,
  },
  {
    name: "modernz file-loaded / chapter-list / duration 稳健化与 livemarkers 节流",
    from: `mp.register_event("file-loaded", function()
    is_image() -- check if file is an image
    state.file_loaded = true
    check_path_url()
    local oos = user_opts.osc_on_start
    if oos == "bottom" or oos == "both" then show_osc() end
    if oos == "top" or oos == "both" then show_wc() end
end)
mp.register_event("start-file", function()
    -- reset ab loop on new file start
    mp.set_property("ab-loop-a", "no")
    mp.set_property("ab-loop-b", "no")
    state.smart_skip_ranges = nil
    request_init()
end)
mp.observe_property("track-list", "native", update_tracklist)
observe_cached("playlist-count", request_init)
observe_cached("playlist-pos-1", request_init)
observe_cached("chapter-list", function ()
    state.chapter_list = state.chapter_list or {}
    table.sort(state.chapter_list, function(a, b) return a.time < b.time end)
    request_init()
end)
observe_cached("duration", function ()
    if user_opts.automatickeyframemode then
        user_opts.seekbarkeyframes = (state.duration or 0) > user_opts.automatickeyframelimit
    end
    if user_opts.livemarkers and state.chapter_list[1] then
        request_init()
    end
end)`,
    to: `mp.register_event("file-loaded", function()
    local prev_img = state.is_image
    is_image() -- check if file is an image
    if prev_img ~= state.is_image then
        request_init()
    end
    state.file_loaded = true
    check_path_url()
    local oos = user_opts.osc_on_start
    if oos == "bottom" or oos == "both" then show_osc() end
    if oos == "top" or oos == "both" then show_wc() end
end)
mp.register_event("start-file", function()
    -- reset ab loop on new file start
    mp.set_property("ab-loop-a", "no")
    mp.set_property("ab-loop-b", "no")
    state.smart_skip_ranges = nil
    state.anibox_last_marker_dur = nil
    request_init()
end)
mp.observe_property("track-list", "native", update_tracklist)
observe_cached("playlist-count", request_init)
observe_cached("playlist-pos-1", request_init)
observe_cached("chapter-list", function ()
    local raw_cl = type(state.chapter_list) == "table" and state.chapter_list or {}
    local clean_cl = {}
    for _, ch in ipairs(raw_cl) do
        if type(ch) == "table" and type(ch.time) == "number" and ch.time == ch.time then
            clean_cl[#clean_cl + 1] = ch
        end
    end
    table.sort(clean_cl, function(a, b) return a.time < b.time end)
    state.chapter_list = clean_cl
    request_init()
end)
observe_cached("duration", function ()
    if user_opts.automatickeyframemode then
        user_opts.seekbarkeyframes = (state.duration or 0) > user_opts.automatickeyframelimit
    end
    if user_opts.livemarkers and type(state.chapter_list) == "table" and state.chapter_list[1] then
        local dur = state.duration or 0
        if not state.anibox_last_marker_dur or math.abs(dur - state.anibox_last_marker_dur) >= 1.0 then
            state.anibox_last_marker_dur = dur
            request_init()
        end
    end
end)`,
  },
]) && ok;

// ── 2. scripts/uosc/lib/menus.lua：多版本读取改用 get_property_native ────────
ok = patchFile("scripts/uosc/lib/menus.lua", "lc-3170-uosc-versions-native", [
  {
    name: "uosc open_anibox_versions_menu 改用 get_property_native 安全解码",
    optional: true,
    from: `	local raw = mp.get_property('user-data/anibox/versions') or ''
	local cur = (mp.get_property('user-data/anibox/version') or ''):gsub('"', ''):match('^%s*(.-)%s*$') or ''
	local parsed = (raw ~= '' and raw ~= '""') and utils.parse_json(raw) or nil`,
    to: `	-- [lc-3170-uosc-versions-native] get_property_native 兼容原生数组、JSON 串与二次编码串
	local raw = mp.get_property_native('user-data/anibox/versions')
	local cur_raw = mp.get_property_native('user-data/anibox/version')
	local cur = (cur_raw ~= nil) and tostring(cur_raw):gsub('"', ''):match('^%s*(.-)%s*$') or ''
	local parsed = raw
	if type(parsed) == 'string' then
		if parsed ~= '' and parsed ~= '""' then
			local ok_p, decoded = pcall(utils.parse_json, parsed)
			parsed = ok_p and decoded or nil
			if type(parsed) == 'string' then
				local ok_p2, decoded2 = pcall(utils.parse_json, parsed)
				if ok_p2 then parsed = decoded2 end
			end
		else
			parsed = nil
		end
	end`,
  },
]) && ok;

// ── 3. scripts/uosc_danmaku/modules/menu.lua：补齐 clear 皮肤与命令行兜底 ────
ok = patchFile("scripts/uosc_danmaku/modules/menu.lua", "lc-3170-danmaku-skin-clear", [
  {
    name: "uosc_danmaku 弹幕菜单皮肤路由补齐 clear 与命令行 anibox_skin",
    from: `function skin_menu_close_target(id)
    if id == "menu_danmaku" then return "uosc" end
    local f = io.open(mp.find_config_file("script-opts/anibox_skin.conf") or "", "r")
    if f then
        for line in f:lines() do
            local v = line:match("^%s*skin%s*=%s*(%S+)")
            if v and v == "glass" then return "modernz" end
        end
        f:close()
    end
    return "uosc"
end

-- [anibox] 菜单发射器：按皮肤决定目标与消息名。
-- 玻璃皮肤 → modernz + "-json" 后缀；带搜索输入框的菜单（palette/on_demand）→ uosc。
function skin_emit_menu(cmd, json, props)
    local target = "uosc"
    local has_search = type(props) == "table" and props.search_style ~= nil
        and props.search_style ~= "disabled"
    if not has_search then
        local f = io.open(mp.find_config_file("script-opts/anibox_skin.conf") or "", "r")
        if f then
            for line in f:lines() do
                local v = line:match("^%s*skin%s*=%s*(%S+)")
                if v and v == "glass" then target = "modernz" end
            end
            f:close()
        end
    end
    local msg = (target == "modernz") and (cmd .. "-json") or cmd
    mp.commandv("script-message-to", target, msg, json)
end

function skin_menu_target(cmd, props)
    -- [anibox] 带搜索输入框的菜单（palette / on_demand）必须由 uosc 渲染 ——
    -- modernz 玻璃弹窗没有内嵌输入框。
    if type(props) == "table" and props.search_style ~= nil
        and props.search_style ~= "disabled" then
        return "uosc"
    end
    local target = "uosc"
    if cmd == "open-menu" or cmd == "update-menu" then
        local f = io.open(mp.find_config_file("script-opts/anibox_skin.conf") or "", "r")
        if f then
            for line in f:lines() do
                local v = line:match("^%s*skin%s*=%s*(%S+)")
                if v and v == "glass" then target = "modernz" end
            end
            f:close()
        end
    end
    return target
end`,
    to: `-- [lc-3170-danmaku-skin-clear] 统一识别 glass / clear 皮肤并优先读命令行 anibox_skin
local function anibox_is_modernz_skin()
    local opt_skin = mp.get_opt("anibox_skin")
    if opt_skin and opt_skin ~= "" then
        return opt_skin == "glass" or opt_skin == "clear"
    end
    local f = io.open(mp.find_config_file("script-opts/anibox_skin.conf") or "", "r")
    if f then
        local hit = false
        for line in f:lines() do
            local v = line:match("^%s*skin%s*=%s*(%S+)")
            if v then hit = (v == "glass" or v == "clear") end
        end
        f:close()
        return hit
    end
    return false
end

function skin_menu_close_target(id)
    if id == "menu_danmaku" then return "uosc" end
    if anibox_is_modernz_skin() then return "modernz" end
    return "uosc"
end

-- [anibox] 菜单发射器：按皮肤决定目标与消息名。
-- 玻璃/透明悬浮皮肤 → modernz + "-json" 后缀；带搜索输入框的菜单（palette/on_demand）→ uosc。
function skin_emit_menu(cmd, json, props)
    local target = "uosc"
    local has_search = type(props) == "table" and props.search_style ~= nil
        and props.search_style ~= "disabled"
    if not has_search and anibox_is_modernz_skin() then
        target = "modernz"
    end
    local msg = (target == "modernz") and (cmd .. "-json") or cmd
    mp.commandv("script-message-to", target, msg, json)
end

function skin_menu_target(cmd, props)
    -- [anibox] 带搜索输入框的菜单（palette / on_demand）必须由 uosc 渲染 ——
    -- modernz 玻璃弹窗没有内嵌输入框。
    if type(props) == "table" and props.search_style ~= nil
        and props.search_style ~= "disabled" then
        return "uosc"
    end
    local target = "uosc"
    if (cmd == "open-menu" or cmd == "update-menu") and anibox_is_modernz_skin() then
        target = "modernz"
    end
    return target
end`,
  },
]) && ok;

// ── 4. scripts/menu/menu.lua：防重入与渲染异常永久锁死 modernz visibility=never ──
ok = patchFile("scripts/menu/menu.lua", "lc-3170-menu-osc-guard", [
  {
    name: "menu.lua set_osc_visibility 防重入覆写 never 与精准恢复",
    from: `local function set_osc_visibility(enable)
    local script_id = mp.get_script_name()
    
    if enable then
        if saved_modernz_visibility ~= nil then
            pcall(mp.commandv, 'script-message-to', 'modernz', 'osc-visibility', saved_modernz_visibility, 'yes')
            saved_modernz_visibility = nil
        end
        pcall(mp.commandv, 'script-message-to', 'uosc', 'disable-elements', script_id, '')
        pcall(mp.commandv, 'script-message', 'osc-visibility', 'auto')

        if saved_osd_level ~= nil then
            local level = saved_osd_level
            saved_osd_level = nil
            osd_restore_token = osd_restore_token + 1
            local token = osd_restore_token
            mp.add_timeout(0.05, function()
                if token == osd_restore_token and mp.get_property_native('osd-level') == 0 then
                    mp.set_property_native('osd-level', level)
                end
            end)
        end
        return
    end

    osd_restore_token = osd_restore_token + 1
    local mz = mp.get_property_native('user-data/osc/visibility')
    if mz ~= nil then
        saved_modernz_visibility = mz
        pcall(mp.commandv, 'script-message-to', 'modernz', 'osc-visibility', 'never', 'yes')
    end
    pcall(mp.commandv, 'script-message-to', 'uosc', 'disable-elements', script_id, 'timeline,controls')
    pcall(mp.commandv, 'script-message', 'osc-visibility', 'never')

    if saved_osd_level == nil then
        saved_osd_level = mp.get_property_native('osd-level')
        mp.set_property_native('osd-level', 0)
    end
end`,
    to: `-- [lc-3170-menu-osc-guard] 防右键菜单重入把 saved_modernz_visibility 覆写成 "never" 导致永久呼不出导航条与关闭键
local function set_osc_visibility(enable)
    local script_id = mp.get_script_name()
    
    if enable then
        local restore = saved_modernz_visibility
        saved_modernz_visibility = nil
        if restore == nil or restore == 'never' then restore = 'auto' end
        pcall(mp.commandv, 'script-message-to', 'modernz', 'osc-visibility', restore, 'yes')
        pcall(mp.commandv, 'script-message-to', 'uosc', 'disable-elements', script_id, '')

        if saved_osd_level ~= nil then
            local level = saved_osd_level
            saved_osd_level = nil
            osd_restore_token = osd_restore_token + 1
            local token = osd_restore_token
            mp.add_timeout(0.05, function()
                if token == osd_restore_token and mp.get_property_native('osd-level') == 0 then
                    mp.set_property_native('osd-level', level)
                end
            end)
        end
        return
    end

    osd_restore_token = osd_restore_token + 1
    local mz = mp.get_property_native('user-data/osc/visibility')
    if saved_modernz_visibility == nil and mz ~= nil and mz ~= 'never' then
        saved_modernz_visibility = mz
    end
    if mz ~= nil then
        pcall(mp.commandv, 'script-message-to', 'modernz', 'osc-visibility', 'never', 'yes')
    end
    pcall(mp.commandv, 'script-message-to', 'uosc', 'disable-elements', script_id, 'timeline,controls')

    if saved_osd_level == nil then
        saved_osd_level = mp.get_property_native('osd-level')
        mp.set_property_native('osd-level', 0)
    end
end`,
  },
  {
    name: "menu.lua show() 中 render() 加 pcall 保护，失败自动恢复 OSC",
    from: `        setup_bindings()
        render()
        if geometry_timer then geometry_timer:kill() end`,
    to: `        setup_bindings()
        local ok_render, err_render = pcall(render)
        if not ok_render then
            msg.error('[menu] render 异常，自动恢复 OSC: ' .. tostring(err_render))
            hide()
            return
        end
        if geometry_timer then geometry_timer:kill() end`,
  },
]) && ok;

if (!ok) process.exit(1);
