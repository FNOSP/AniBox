-- anibox_subtitle.lua
-- AniBox · 桌面端 MPV 全功能字幕调节与持久化模块
-- ─────────────────────────────────────────────────────────────────────────
-- 职责：
--   1. 全套字幕外观与排版调节：字号缩放、垂直位置、精细时间偏移、文字颜色、
--      不透明度、描边粗细、阴影深度、背景底框、字体、加粗、ASS 渲染模式、
--      次字幕（双语）与位置、黑边输出、PGS 图形字幕亮度与常用字幕工具入口；
--   2. ASS/SSA 字幕等比缩放防双语叠字：
--      在 sub-ass-override=scale 模式下解析 sub-ass-extradata 的 [V4+ Styles]/[V4 Styles]，
--      将每个样式的非零 MarginL/MarginR/MarginV 按 sub-scale 同倍率写入
--      sub-ass-style-overrides（既让字号生效且双语不叠字，又保留 \pos 歌词原位不跑偏）；
--   3. 跨会话持久化：读写 %APPDATA%\com.anibox.app\anibox-subtitle.json（与桌面端
--      主应用「设置 > 字幕」共源），升级不覆盖；支持 reload-config 热更新；
--   4. 三皮肤统一实时刷新菜单：支持 ModernGlass（clear / glass）液态玻璃弹窗
--      与 uosc 菜单协议，连续点击步进原地刷新数值不关闭弹窗。
-- ─────────────────────────────────────────────────────────────────────────

local mp = require 'mp'
local msg = require 'mp.msg'
local utils = require 'mp.utils'

local SCRIPT = mp.get_script_name()
local MENU_TYPE = 'anibox-subtitle-controls'
local SECONDARY_MENU_TYPE = 'anibox-subtitle-secondary'
local APP_ID = 'com.anibox.app'
local PERSIST_NAME = 'anibox-subtitle.json'
local SCHEMA_VERSION = 2
local SCALE_MIN = 0.50
local SCALE_MAX = 5.00
local POS_MAX = 130
local SEC_SCALE_MIN = 0.50
local SEC_SCALE_MAX = 1.25

local DEFAULTS = {
    schemaVersion = SCHEMA_VERSION,
    scale = 1.0,
    pos = 100,
    secondaryPos = 0,
    secondaryLayout = 'top',
    secondaryScale = 0.85,
    secondaryGap = 'normal',
    color = '#FFFFFF',
    opacity = 1.0,
    borderSize = 2.6,
    shadowOffset = 1.5,
    bgOpacity = 0.0,
    bold = false,
    font = '',
    assOverride = 'scale',
    useMargins = true,
    assForceMargins = true,
    stretchImageSubs = true,
    pgsNativeSharp = true,
}

local COLOR_PRESETS = {
    { hex = '#FFFFFF', label = '纯白（默认）' },
    { hex = '#FFF3D6', label = '暖白' },
    { hex = '#FFD54F', label = '金黄' },
    { hex = '#FFF59D', label = '浅黄' },
    { hex = '#80DEEA', label = '天青' },
    { hex = '#F48FB1', label = '淡粉' },
    { hex = '#A5D6A7', label = '薄荷绿' },
}

local OPACITY_PRESETS = {
    { val = 1.0, label = '100%（不透明）' },
    { val = 0.9, label = '90%' },
    { val = 0.8, label = '80%' },
    { val = 0.7, label = '70%' },
    { val = 0.6, label = '60%' },
}

local BORDER_PRESETS = {
    { val = 0.0, label = '无描边' },
    { val = 1.5, label = '细描边（1.5）' },
    { val = 2.6, label = '标准（2.6）' },
    { val = 3.5, label = '较粗（3.5）' },
    { val = 4.5, label = '粗描边（4.5）' },
}

local SHADOW_PRESETS = {
    { val = 0.0, label = '无阴影' },
    { val = 1.0, label = '轻阴影（1.0）' },
    { val = 1.5, label = '标准（1.5）' },
    { val = 2.5, label = '重阴影（2.5）' },
}

local BG_PRESETS = {
    { val = 0.0, label = '无底框（描边阴影）' },
    { val = 0.35, label = '轻黑底框（35%）' },
    { val = 0.60, label = '中黑底框（60%）' },
    { val = 0.82, label = '深黑底框（82%）' },
}

local FONT_PRESETS = {
    { val = '', label = '默认（随包思源黑体）' },
    { val = 'Microsoft YaHei', label = '微软雅黑' },
    { val = 'Noto Sans CJK SC', label = 'Noto Sans CJK SC' },
    { val = 'SimHei', label = '黑体' },
    { val = 'KaiTi', label = '楷体' },
    { val = 'SimSun', label = '宋体' },
    { val = 'FangSong', label = '仿宋' },
}

local SCALE_PRESETS = {
    { val = 0.50, label = '50%（极小）' },
    { val = 0.75, label = '75%（小）' },
    { val = 0.90, label = '90%（较小）' },
    { val = 1.00, label = '100%（标准）' },
    { val = 1.20, label = '120%（稍大）' },
    { val = 1.50, label = '150%（大）' },
    { val = 2.00, label = '200%（较大）' },
    { val = 2.50, label = '250%（特大）' },
    { val = 3.00, label = '300%（超大）' },
    { val = 4.00, label = '400%（极大）' },
    { val = 5.00, label = '500%（最大）' },
}

local POS_PRESETS = {
    { val = 100, label = '100（默认底部黑边）' },
    { val = 108, label = '108（黑边更贴底 / PGS）' },
    { val = 95, label = '95（微抬）' },
    { val = 90, label = '90（偏下）' },
    { val = 85, label = '85（适中）' },
    { val = 75, label = '75（中下）' },
    { val = 10, label = '10（顶部）' },
}

local SECONDARY_LAYOUT_PRESETS = {
    { val = 'top', label = '上下分置（顶/底黑边）', short = '顶/底黑边', hint = '经典' },
    { val = 'bottom', label = '底部对照（主上 / 次下）', short = '底部对照', hint = '中英推荐' },
    { val = 'bottom_above', label = '底部对照（次上 / 主下）', short = '底部反序', hint = '副语在上' },
}

local SECONDARY_GAP_PRESETS = {
    { val = 'compact', label = '紧凑', hint = '贴近黑边' },
    { val = 'normal', label = '标准', hint = '防重叠推荐' },
    { val = 'wide', label = '宽松', hint = '多行大间距' },
}

local SECONDARY_SCALE_PRESETS = {
    { val = 0.75, label = '75%（精致小字）' },
    { val = 0.85, label = '85%（主次分明）' },
    { val = 1.00, label = '100%（与主字幕等大）' },
}

local SECONDARY_POS_PRESETS = {
    { val = 0, label = '0（最顶黑边）' },
    { val = 8, label = '8（偏上）' },
    { val = 15, label = '15（中上）' },
    { val = 25, label = '25（靠中）' },
}

local ASS_MODE_PRESETS = {
    { val = 'scale', label = '智能缩放', hint = '推荐' },
    { val = 'no', label = '原样特效', hint = 'ASS 原样式' },
    { val = 'force', label = '强制自定义样式', hint = '覆写颜色底框' },
    { val = 'strip', label = '纯文本剥离', hint = '仅留文本' },
}

local NON_ASS_CODECS = {
    subrip = true, srt = true, webvtt = true, vtt = true,
    mov_text = true, text = true, ttml = true, eia_608 = true,
    hdmv_pgs_subtitle = true, pgs = true, pgssub = true,
    dvd_subtitle = true, dvdsub = true, dvb_subtitle = true,
    xsub = true, arib_caption = true,
}

local cfg = {}
local INITIAL_SUB_FONT = mp.get_property('sub-font') or 'sans-serif'
local INITIAL_SUB_MARGIN_Y = mp.get_property_number('sub-margin-y') or 34
local last_ass_overrides = ''
local last_main_anchor = 'sub_settings'
local applying_internal = false
local osc_top_margin = 0
local osc_bottom_margin = 0
local osc_sync_timer = nil
local recheck_timers = {}
local persist_timer = nil
local applied_props = {}

-- ─────────────────────── 工具函数 ───────────────────────

local function clamp(v, lo, hi)
    if v < lo then return lo end
    if v > hi then return hi end
    return v
end

local function round_step(v, step)
    return math.floor((v / step) + 0.5) * step
end

local function trim(s)
    return (tostring(s or ''):gsub('^%s+', ''):gsub('%s+$', ''))
end

local function norm_hex(hex)
    local s = trim(hex):upper()
    if s:match('^#%x%x%x%x%x%x$') then return s end
    return DEFAULTS.color
end

local function norm_ass_mode(m)
    if m == 'no' or m == 'yes' or m == 'scale' or m == 'force' or m == 'strip' then
        return m
    end
    return DEFAULTS.assOverride
end

local function norm_secondary_layout(v)
    if v == 'top' or v == 'bottom' or v == 'bottom_above' then
        return v
    end
    return DEFAULTS.secondaryLayout
end

local function norm_secondary_gap(v)
    if v == 'compact' or v == 'normal' or v == 'wide' then
        return v
    end
    return DEFAULTS.secondaryGap
end

local function sanitize(raw)
    local has_raw = type(raw) == 'table'
    raw = has_raw and raw or {}
    local raw_ver = tonumber(raw.schemaVersion) or 0
    local migrated = has_raw and raw_ver < SCHEMA_VERSION
    local function num(k, lo, hi, step)
        local n = tonumber(raw[k])
        if not n or n ~= n then n = DEFAULTS[k] end
        n = clamp(n, lo, hi)
        if step then n = round_step(n, step) end
        return n
    end
    local function flag(k)
        if raw[k] == nil then return DEFAULTS[k] end
        return raw[k] == true or raw[k] == 'yes' or raw[k] == 1
    end
    local use_margins = flag('useMargins')
    local ass_force_margins = flag('assForceMargins')
    local stretch_image_subs = flag('stretchImageSubs')
    -- v1 -> v2 平滑迁移：旧版默认关闭 ASS/PGS 黑边导致 2.39:1 宽银幕原盘字幕压在画面上；
    -- 仅对尚未升至 v2 的旧配置一次性打开全格式黑边默认，升至 v2 后完全尊重用户手动关闭。
    if migrated then
        use_margins = true
        ass_force_margins = true
        stretch_image_subs = true
    end
    return {
        schemaVersion = SCHEMA_VERSION,
        scale = num('scale', SCALE_MIN, SCALE_MAX, 0.05),
        pos = math.floor(num('pos', 0, POS_MAX, 1) + 0.5),
        secondaryPos = math.floor(num('secondaryPos', 0, 100, 1) + 0.5),
        secondaryLayout = norm_secondary_layout(raw.secondaryLayout),
        secondaryScale = num('secondaryScale', SEC_SCALE_MIN, SEC_SCALE_MAX, 0.05),
        secondaryGap = norm_secondary_gap(raw.secondaryGap),
        color = norm_hex(raw.color),
        opacity = num('opacity', 0.4, 1.0, 0.05),
        borderSize = num('borderSize', 0.0, 6.0, 0.1),
        shadowOffset = num('shadowOffset', 0.0, 5.0, 0.1),
        bgOpacity = num('bgOpacity', 0.0, 1.0, 0.01),
        bold = flag('bold'),
        font = trim(raw.font or ''):gsub('[\r\n]', ''),
        assOverride = norm_ass_mode(raw.assOverride),
        useMargins = use_margins,
        assForceMargins = ass_force_margins,
        stretchImageSubs = stretch_image_subs,
        pgsNativeSharp = flag('pgsNativeSharp'),
    }, migrated
end

local function expand_path(p)
    local ok, r = pcall(function() return mp.command_native({ 'expand-path', p }) end)
    return ok and r or p
end

local function persist_paths()
    local out = {}
    local appdata = os.getenv('APPDATA')
    if appdata and appdata ~= '' then
        out[#out + 1] = appdata:gsub('\\', '/') .. '/' .. APP_ID .. '/' .. PERSIST_NAME
    else
        local xdg = os.getenv('XDG_CONFIG_HOME')
        local home = os.getenv('HOME')
        if xdg and xdg ~= '' then
            out[#out + 1] = xdg:gsub('\\', '/') .. '/' .. APP_ID .. '/' .. PERSIST_NAME
        elseif home and home ~= '' then
            out[#out + 1] = home:gsub('\\', '/') .. '/.config/' .. APP_ID .. '/' .. PERSIST_NAME
        end
    end
    out[#out + 1] = expand_path('~~/' .. PERSIST_NAME)
    return out
end

local function read_file(path)
    local f = io.open(path, 'rb')
    if not f then return nil end
    local data = f:read('*a')
    f:close()
    return data
end

local function file_mtime(path)
    if not utils.file_info then return 0 end
    local ok, info = pcall(utils.file_info, path)
    if ok and info and info.mtime then return tonumber(info.mtime) or 0 end
    return 0
end

local function load_persisted()
    local best_tbl, best_mtime = nil, -1
    for _, p in ipairs(persist_paths()) do
        local text = read_file(p)
        if text and text ~= '' then
            local ok, parsed = pcall(utils.parse_json, text)
            if ok and type(parsed) == 'table' then
                local mt = file_mtime(p)
                if mt >= best_mtime then
                    best_tbl, best_mtime = parsed, mt
                end
            end
        end
    end
    return sanitize(best_tbl)
end

local function save_persisted()
    local ok_json, body = pcall(utils.format_json, cfg)
    if not ok_json or not body then return false end
    for _, p in ipairs(persist_paths()) do
        local f = io.open(p, 'wb')
        if f then
            local ok = f:write(body .. '\n')
            f:close()
            if ok then
                msg.verbose('[anibox_subtitle] 已保存字幕设置到 ' .. p)
                return true
            end
        end
    end
    msg.warn('[anibox_subtitle] 保存字幕设置失败')
    return false
end

local function schedule_save()
    if persist_timer then persist_timer:kill() end
    persist_timer = mp.add_timeout(0.35, function()
        persist_timer = nil
        save_persisted()
    end)
end

local function toast(text)
    local clean = tostring(text or ''):gsub('%s*\n%s*', ' ')
    local ok = pcall(function()
        mp.commandv('script-message-to', 'fntv_status_stack', 'flash', 'subtitle-msg', clean, '3200')
    end)
    if not ok then
        pcall(function() mp.osd_message(clean, 2.5) end)
    end
end

local function skin_is_glass()
    local opt_skin = mp.get_opt('anibox_skin')
    if opt_skin and opt_skin ~= '' then
        return opt_skin == 'glass' or opt_skin == 'clear'
    end
    local f = io.open(mp.find_config_file('script-opts/anibox_skin.conf') or '', 'r')
    if not f then return false end
    local glass = false
    for line in f:lines() do
        local v = line:match('^%s*skin%s*=%s*(%S+)')
        if v then glass = (v == 'glass' or v == 'clear') end
    end
    f:close()
    return glass
end

-- ─────────────────────── ASS 每样式 Margin 同步缩放 ───────────────────────

local function active_sub_track()
    local tracks = mp.get_property_native('track-list') or {}
    local sid = mp.get_property_number('sid')
    for _, t in ipairs(tracks) do
        if t.type == 'sub' and t.title ~= 'uosc_danmaku' then
            if sid and t.id == sid then return t end
            if not sid and t.selected and (t['main-selection'] == nil or t['main-selection'] == 0) then
                return t
            end
        end
    end
    return nil
end

local function is_explicitly_non_ass(codec)
    local c = trim(codec):lower()
    if c == '' then return false end
    if c == 'ass' or c == 'ssa' or c:find('ass', 1, true) or c:find('ssa', 1, true) then
        return false
    end
    if NON_ASS_CODECS[c] then return true end
    return c:find('pgs', 1, true) ~= nil
        or c:find('vobsub', 1, true) ~= nil
        or c:find('dvd_sub', 1, true) ~= nil
        or c:find('dvb_sub', 1, true) ~= nil
end

local function is_current_track_ass()
    local tr = active_sub_track()
    if not tr then return false end
    local c = trim(tr.codec):lower()
    if c == 'ass' or c == 'ssa' or c:find('ass', 1, true) or c:find('ssa', 1, true) then
        return true
    end
    if is_explicitly_non_ass(c) then return false end
    local ex = mp.get_property('sub-ass-extradata') or ''
    return ex:lower():find('[v4+ styles]', 1, true) ~= nil
        or ex:lower():find('[v4 styles]', 1, true) ~= nil
end

local function split_csv(line)
    local out = {}
    local start = 1
    while true do
        local pos = line:find(',', start, true)
        if not pos then
            out[#out + 1] = line:sub(start)
            break
        end
        out[#out + 1] = line:sub(start, pos - 1)
        start = pos + 1
    end
    return out
end

local function is_safe_style_name(name)
    if not name or name == '' then return false end
    if name:find('[=.,\r\n%c]') then return false end
    return true
end

local function parse_margin(raw)
    local n = tonumber(trim(raw))
    if not n or n ~= n then return 0 end
    local r = math.floor(n + 0.5)
    return r > 0 and r or 0
end

-- 解析 [V4+ Styles] / [V4 Styles] 中每个样式的 MarginL / MarginR / MarginV
-- 同时读取 [Script Info] 的 PlayResX / PlayResY，在超高倍率（如 300%~500%）下给极端边距设安全上界防挤出画面
local function build_ass_margin_overrides(extradata, scale)
    if not extradata or extradata == '' then return '' end
    if not scale or math.abs(scale - 1.0) < 0.005 then return '' end

    local cleaned = extradata:gsub('^\239\187\191', '')
    local in_info = false
    local in_styles = false
    local is_v4_plus = true
    local play_res_x, play_res_y = 0, 0
    local idx_name, idx_l, idx_r, idx_v = nil, nil, nil, nil
    local order, by_name = {}, {}

    for raw_line in (cleaned .. '\n'):gmatch('(.-)\r?\n') do
        local line = trim(raw_line)
        if line ~= '' and line:sub(1, 1) ~= ';' and line:sub(1, 2) ~= '!:' then
            if line:sub(1, 1) == '[' and line:sub(-1) == ']' then
                local sec = trim(line:sub(2, -2)):lower()
                if sec == 'script info' then
                    in_info = true
                    in_styles = false
                elseif sec == 'v4+ styles' or sec == 'v4 styles' or sec == 'v4+ styles+' then
                    in_info = false
                    in_styles = true
                    is_v4_plus = sec:sub(1, 3) == 'v4+'
                    idx_name, idx_l, idx_r, idx_v = nil, nil, nil, nil
                elseif in_styles then
                    break
                else
                    in_info = false
                end
            elseif in_info then
                local low = line:lower()
                if low:sub(1, 9) == 'playresx:' then
                    local n = tonumber(trim(line:sub(10)))
                    if n and n > 0 then play_res_x = n end
                elseif low:sub(1, 9) == 'playresy:' then
                    local n = tonumber(trim(line:sub(10)))
                    if n and n > 0 then play_res_y = n end
                end
            elseif in_styles then
                local low = line:lower()
                if low:sub(1, 7) == 'format:' then
                    local cols = split_csv(line:sub(8))
                    for i, c in ipairs(cols) do
                        local k = trim(c):lower()
                        if k == 'name' then idx_name = i
                        elseif k == 'marginl' then idx_l = i
                        elseif k == 'marginr' then idx_r = i
                        elseif k == 'marginv' then idx_v = i end
                    end
                elseif low:sub(1, 6) == 'style:' then
                    local cols = split_csv(line:sub(7))
                    local ni = idx_name or 1
                    local li = idx_l or (is_v4_plus and 20 or 14)
                    local ri = idx_r or (is_v4_plus and 21 or 15)
                    local vi = idx_v or (is_v4_plus and 22 or 16)
                    local max_i = math.max(ni, li, ri, vi)
                    if #cols >= max_i then
                        local name = trim(cols[ni]):gsub('^%*+', '')
                        name = trim(name)
                        if is_safe_style_name(name) then
                            if not by_name[name] then
                                order[#order + 1] = name
                            end
                            by_name[name] = {
                                l = parse_margin(cols[li]),
                                r = parse_margin(cols[ri]),
                                v = parse_margin(cols[vi]),
                            }
                        end
                    end
                end
            end
        end
    end

    if #order == 0 then return '' end
    local max_lr = play_res_x > 0 and math.floor(play_res_x * 0.35 + 0.5) or nil
    local max_v = play_res_y > 0 and math.floor(play_res_y * 0.45 + 0.5) or nil
    local function scaled_margin(v, cap)
        local out = math.max(0, math.floor(v * scale + 0.5))
        if cap and out > cap then return cap end
        return out
    end
    local entries = {}
    for _, name in ipairs(order) do
        local m = by_name[name]
        if m.l > 0 then
            entries[#entries + 1] = string.format('%s.MarginL=%d', name, scaled_margin(m.l, max_lr))
        end
        if m.r > 0 then
            entries[#entries + 1] = string.format('%s.MarginR=%d', name, scaled_margin(m.r, max_lr))
        end
        if m.v > 0 then
            entries[#entries + 1] = string.format('%s.MarginV=%d', name, scaled_margin(m.v, max_v))
        end
    end
    return table.concat(entries, ',')
end

local function set_ass_overrides_if_changed(overrides)
    overrides = overrides or ''
    if overrides == last_ass_overrides then return end
    local ok = pcall(function()
        mp.set_property('sub-ass-style-overrides', overrides)
    end)
    if ok then
        last_ass_overrides = overrides
        msg.verbose(string.format('[anibox_subtitle] ASS Margin overrides updated (scale=%.2f, len=%d)',
            cfg.scale, #overrides))
    end
end

local function sync_ass_margin_scaling(extradata_override)
    local override_mode = mp.get_property('sub-ass-override') or cfg.assOverride
    if override_mode ~= 'scale' then
        set_ass_overrides_if_changed('')
        return
    end
    local scale = mp.get_property_number('sub-scale') or cfg.scale
    if math.abs(scale - 1.0) < 0.005 then
        set_ass_overrides_if_changed('')
        return
    end
    local tr = active_sub_track()
    if tr and is_explicitly_non_ass(tr.codec) then
        set_ass_overrides_if_changed('')
        return
    end
    local sid = mp.get_property('sid') or 'no'
    if sid == 'no' or sid == '' then
        set_ass_overrides_if_changed('')
        return
    end
    local extradata = (extradata_override and extradata_override ~= '')
        and extradata_override
        or (mp.get_property('sub-ass-extradata') or '')
    if extradata == '' and tr and tr.external and type(tr['external-filename']) == 'string' then
        local ext_path = tr['external-filename']
        local low = ext_path:lower()
        if low:sub(-4) == '.ass' or low:sub(-4) == '.ssa' then
            local raw = read_file(ext_path)
            if raw and #raw > 0 then
                extradata = raw:sub(1, 65536)
            end
        end
    end
    local overrides = build_ass_margin_overrides(extradata, scale)
    set_ass_overrides_if_changed(overrides)
end

local function cancel_rechecks()
    for _, t in ipairs(recheck_timers) do
        pcall(function() t:kill() end)
    end
    recheck_timers = {}
end

local function schedule_ass_rechecks()
    cancel_rechecks()
    for _, delay in ipairs({ 0.15, 0.45 }) do
        recheck_timers[#recheck_timers + 1] = mp.add_timeout(delay, function()
            sync_ass_margin_scaling()
        end)
    end
end

-- ─────────────────────── 应用全部字幕属性到 mpv ───────────────────────

local function format_argb(rgb_hex, opacity)
    local rgb = norm_hex(rgb_hex):sub(2)
    local a = clamp(math.floor(clamp(opacity, 0.0, 1.0) * 255 + 0.5), 0, 255)
    return string.format('#%02X%s', a, rgb)
end

local function is_image_sub_codec(codec)
    local c = trim(codec):lower()
    if c == '' then return false end
    return c:find('pgs', 1, true) ~= nil
        or c:find('vobsub', 1, true) ~= nil
        or c:find('dvd_sub', 1, true) ~= nil
        or c:find('dvb_sub', 1, true) ~= nil
        or c == 'dvdsub' or c == 'pgssub' or c == 'xsub'
end

local function is_danmaku_track(t)
    if type(t) ~= 'table' then return false end
    if t.title == 'uosc_danmaku' then return true end
    local ext = tostring(t['external-filename'] or '')
    return t.external == true and ext:find('danmaku-render-', 1, true) ~= nil
end

local function find_sub_track_by_id(id_num)
    if not id_num then return nil end
    for _, t in ipairs(mp.get_property_native('track-list') or {}) do
        if t.type == 'sub' and t.id == id_num then
            return t
        end
    end
    return nil
end

local function raw_secondary_sub_track()
    local ssid = mp.get_property('secondary-sid')
    if not ssid or ssid == '' or ssid == 'no' or ssid == 'auto' then return nil end
    return find_sub_track_by_id(tonumber(ssid))
end

local function is_danmaku_using_secondary()
    local tr = raw_secondary_sub_track()
    return is_danmaku_track(tr)
end

-- 仅当副字幕槽挂载的是真实字幕轨（严格排除 uosc_danmaku 弹幕轨）才返回该轨
local function active_secondary_sub_track()
    local tr = raw_secondary_sub_track()
    if not tr or is_danmaku_track(tr) then return nil end
    return tr
end

local function has_active_secondary_sub()
    return active_secondary_sub_track() ~= nil
end

local function is_bottom_bilingual_active()
    return has_active_secondary_sub()
        and (cfg.secondaryLayout == 'bottom' or cfg.secondaryLayout == 'bottom_above')
end

-- 读取当前窗口/全屏真实黑边占比与物理高度：
-- 2.39:1 宽银幕在 4K 16:9 屏上 video_ratio≈0.744、mb_ratio≈0.128、osd_h=2160；16:9 无黑边片源 video_ratio=1.0、mb_ratio=0
local function get_blackbar_metrics()
    local dim = mp.get_property_native('osd-dimensions')
    if type(dim) ~= 'table' then
        return 1.0, 0.0, false, 0
    end
    local h = tonumber(dim.h) or 0
    local mt = math.max(0, tonumber(dim.mt) or 0)
    local mb = math.max(0, tonumber(dim.mb) or 0)
    if h <= 0 then
        return 1.0, 0.0, false, 0
    end
    local video_ratio = clamp((h - mt - mb) / h, 0.50, 1.0)
    local mb_ratio = clamp(mb / h, 0.0, 0.35)
    local has_bars = (mt >= 8 or mb >= 8) and video_ratio < 0.96
    return video_ratio, mb_ratio, has_bars, h
end

-- 蓝光 PGS 位图锐度补偿：
-- vo=gpu-next (libplacebo) 对位图 overlay 写死了硬件双线性采样，4K 屏 (2160p) 上放大 1.48x/2.0x 会把
-- 1080p 蓝光繁体中文笔画拉糊（锐度仅 36~55）。开启 pgsNativeSharp 时，高分屏按 1080/osd_h 做 1:1 物理
-- 点对点映射（4K 全屏精确 0.50，0% 双线性插值模糊，实测锐度飙升至 128.7 追平 4K 矢量字幕）；
-- 1080p/低分屏或关闭点对点时则按 video_ratio 抵消 stretch-image-subs-to-screen 的 1.34x 拉伸放大。
local function image_sub_scale_comp(tr)
    if not (tr and is_image_sub_codec(tr.codec) and cfg.stretchImageSubs) then
        return 1.0
    end
    local video_ratio, _, has_bars, osd_h = get_blackbar_metrics()
    local bar_comp = has_bars and clamp(video_ratio, 0.72, 1.0) or 1.0
    if cfg.pgsNativeSharp and osd_h > 1080 then
        local p2p_comp = clamp(1080 / osd_h, 0.45, 1.0)
        return math.min(p2p_comp, bar_comp)
    end
    return bar_comp
end

local function effective_main_scale()
    local comp = image_sub_scale_comp(active_sub_track())
    return clamp(round_step(cfg.scale * comp, 0.01), 0.35, 5.0)
end

local function effective_secondary_scale()
    local sec_tr = active_secondary_sub_track()
    local comp = image_sub_scale_comp(sec_tr)
    local _, _, _, osd_h = get_blackbar_metrics()
    -- 4K 高分屏点对点锐利模式下，蓝光原盘英文 PGS 本身已小于中文；默认 100%/85% 时保持次字幕同为
    -- 1:1 原像素 (0.50)，避免再乘 0.85 变成 0.425 引入非整数倍缩糊（用户主动改 75%/100% 或改字号则按设定缩放）
    if cfg.pgsNativeSharp and osd_h >= 1800 and sec_tr and is_image_sub_codec(sec_tr.codec)
        and cfg.stretchImageSubs and math.abs(cfg.scale - 1.0) < 0.01 and math.abs(cfg.secondaryScale - 0.85) < 0.01 then
        return clamp(round_step(comp, 0.01), 0.35, 5.0)
    end
    return clamp(round_step(cfg.scale * cfg.secondaryScale * comp, 0.01), 0.35, 5.0)
end

local function set_prop_cached(name, val, kind)
    local prev = applied_props[name]
    if kind == 'number' then
        if prev ~= nil and math.abs(prev - val) < 0.0005 then return end
        local ok = pcall(function() mp.set_property_number(name, val) end)
        if ok then applied_props[name] = val end
    elseif kind == 'bool' then
        if prev == val then return end
        local ok = pcall(function() mp.set_property_bool(name, val) end)
        if ok then applied_props[name] = val end
    else
        if prev == val then return end
        local ok = pcall(function() mp.set_property(name, val) end)
        if ok then applied_props[name] = val end
    end
end

local function apply_scales_to_mpv()
    applying_internal = true
    set_prop_cached('sub-scale', effective_main_scale(), 'number')
    -- 仅当存在真实次字幕（非无次字幕、非 uosc_danmaku 弹幕轨）时同步次字幕倍率，
    -- 避免关闭次字幕瞬间写入 0.50/0.85 污染即将接管副字幕槽的原生弹幕轨
    if has_active_secondary_sub() then
        set_prop_cached('secondary-sub-scale', effective_secondary_scale(), 'number')
    end
    applying_internal = false
end

local function gap_extra_pct()
    if cfg.secondaryGap == 'compact' then return -2 end
    if cfg.secondaryGap == 'wide' then return 4 end
    return 0
end

-- 计算主/次字幕实时垂直位置（支持宽银幕 PGS 真黑边下沉 + 4K 点对点全黑边双语 + 顶/底栏 OSC 原子避让防叠字）
local function compute_effective_positions()
    local main_tr = active_sub_track()
    local sec_tr = active_secondary_sub_track()
    local main_is_img = main_tr ~= nil and is_image_sub_codec(main_tr.codec)
    local sec_is_img = sec_tr ~= nil and is_image_sub_codec(sec_tr.codec)
    local _, mb_ratio, has_bars, osd_h = get_blackbar_metrics()
    local osc_open = osc_bottom_margin and osc_bottom_margin > 0.005
    local osc_limit = osc_open and math.floor((1.0 - osc_bottom_margin) * 100) or 100
    local osc_top_open = osc_top_margin and osc_top_margin > 0.005
    local osc_top_limit = osc_top_open and clamp(math.ceil(osc_top_margin * 100) + 4, 6, 30) or 0

    -- 2.39:1 蓝光原盘 PGS 通常画在 1080p 画布 y=860~930（未落入 y=942~1080 底黑边）；
    -- 仅对 PGS 位图在黑边存在且未唤出底栏时追加下沉偏移（mpv 对 PGS 自带底边安全钳制不会裁屏），
    -- 文本字幕（SRT/ASS）绝不超过 100 以免掉出视口。
    local pgs_drop = (cfg.stretchImageSubs and has_bars and mb_ratio > 0.015 and not osc_open)
        and clamp(math.floor(mb_ratio * 108 + 0.5), 4, 18)
        or 0

    local text_base = clamp(cfg.pos, 0, 100)
    local text_bottom = (osc_open and osc_limit >= 20 and text_base > osc_limit) and osc_limit or text_base

    if not is_bottom_bilingual_active() then
        local main_pos
        if main_is_img then
            local img_base = clamp(cfg.pos, 0, POS_MAX)
            if osc_open and osc_limit >= 20 then
                main_pos = math.min(img_base, osc_limit)
            elseif img_base >= 90 and img_base <= 105 then
                main_pos = clamp(img_base + pgs_drop, 0, POS_MAX)
            else
                main_pos = img_base
            end
        else
            main_pos = text_bottom
        end
        local top_sec_pos = clamp(cfg.secondaryPos, 0, 100)
        if osc_top_open and top_sec_pos < osc_top_limit then
            top_sec_pos = osc_top_limit
        end
        return main_pos, top_sec_pos
    end

    local extra = gap_extra_pct()
    local eff_main_s = effective_main_scale()
    local eff_sec_s = effective_secondary_scale()
    local is_4k_p2p = cfg.pgsNativeSharp and cfg.stretchImageSubs and osd_h >= 1800 and math.abs(cfg.scale - 1.0) <= 0.15
    -- 双 PGS 在底栏弹出（或无黑边）时的防叠字安全间距：按逻辑字号计算，绝不用压缩后的 0.63 导致间距骤缩叠字
    local logical_max_s = math.max(cfg.scale, cfg.scale * cfg.secondaryScale)
    local pgs_open_gap = is_4k_p2p
        and clamp(math.floor(9.0 * logical_max_s + 0.5) + extra, 7, 24)
        or clamp(math.floor(12.5 * logical_max_s + 0.5) + extra, 10, 28)

    if cfg.secondaryLayout == 'bottom' then
        -- 底部中英对照（主上 / 次下）：次字幕稳落底黑边下沿，主字幕自适应留足安全行距防重叠
        if sec_is_img then
            local sec_base = clamp(cfg.pos, 40, 115)
            local sec_pos = (osc_open and osc_limit >= 20)
                and math.min(sec_base, osc_limit)
                or clamp(sec_base + pgs_drop, 40, POS_MAX)
            local main_pos
            if main_is_img then
                if osc_open and osc_limit >= 20 then
                    main_pos = clamp(sec_pos - pgs_open_gap, 30, 95)
                elseif pgs_drop > 0 then
                    -- 4K 点对点下中英两条高度小，主 102 + 次 114 可让两条完整落进纯底黑边、0 像素挡画面；
                    -- 2K/1080p 下主 98 + 次 114 保证即使极底 y=1050 原盘也分层不撞字
                    local base_main = is_4k_p2p
                        and clamp(math.min(cfg.pos, 100) + 2 - extra, 35, 104)
                        or clamp(math.min(cfg.pos, 100) - clamp(2 + extra, 0, 10), 35, 100)
                    main_pos = base_main
                else
                    main_pos = clamp(sec_pos - pgs_open_gap, 30, 95)
                end
            else
                local gap = clamp(math.floor(8.5 * eff_sec_s + 0.5) + extra, 6, 24)
                main_pos = clamp(text_bottom - gap, 35, 95)
            end
            return main_pos, sec_pos
        else
            local sec_pos = text_bottom
            local gap = clamp(math.floor(8.2 * eff_sec_s + 0.5) + extra, 6, 26)
            local main_pos = clamp(text_bottom - gap, 35, 95)
            return main_pos, sec_pos
        end
    else
        -- 底部双语对照（次上 / 主下）：主字幕稳落底黑边下沿，次字幕稳居正上方防重叠
        if main_is_img then
            local main_base = clamp(cfg.pos, 40, 115)
            local main_pos = (osc_open and osc_limit >= 20)
                and math.min(main_base, osc_limit)
                or clamp(main_base + pgs_drop, 40, POS_MAX)
            local sec_pos
            if sec_is_img then
                if osc_open and osc_limit >= 20 then
                    sec_pos = clamp(main_pos - pgs_open_gap, 30, 95)
                elseif pgs_drop > 0 then
                    local base_sec = is_4k_p2p
                        and clamp(math.min(cfg.pos, 100) + 2 - extra, 35, 104)
                        or clamp(math.min(cfg.pos, 100) - clamp(2 + extra, 0, 10), 35, 100)
                    sec_pos = base_sec
                else
                    sec_pos = clamp(main_pos - pgs_open_gap, 30, 95)
                end
            else
                local gap = clamp(math.floor(8.5 * eff_main_s + 0.5) + extra, 6, 24)
                sec_pos = clamp(text_bottom - gap, 35, 95)
            end
            return main_pos, sec_pos
        else
            local main_pos = text_bottom
            local gap = clamp(math.floor(8.2 * eff_main_s + 0.5) + extra, 6, 26)
            local sec_pos = clamp(text_bottom - gap, 35, 95)
            return main_pos, sec_pos
        end
    end
end

local function apply_positions_to_mpv(force)
    local main_pos, sec_pos = compute_effective_positions()
    local has_real_sec = has_active_secondary_sub()
    if force then
        applied_props['sub-pos'] = nil
        applied_props['secondary-sub-pos'] = nil
        applied_props['sub-margin-y'] = nil
    end
    applying_internal = true
    set_prop_cached('sub-pos', main_pos, 'number')
    -- 仅当副字幕槽挂载的是真实次字幕时才写入 secondary-sub-pos，绝不覆盖弹幕轨或在关次字幕瞬间抢写
    if has_real_sec then
        set_prop_cached('secondary-sub-pos', sec_pos, 'number')
    end
    local target_margin_y = INITIAL_SUB_MARGIN_Y
    if is_bottom_bilingual_active() then
        target_margin_y = 10
    elseif cfg.useMargins or cfg.assForceMargins then
        target_margin_y = 14
    end
    set_prop_cached('sub-margin-y', target_margin_y, 'number')
    applying_internal = false
end

local function apply_all_to_mpv(include_pos, force)
    local has_real_sec = has_active_secondary_sub()
    if force then applied_props = {} end
    applying_internal = true
    set_prop_cached('sub-ass-override', cfg.assOverride, 'string')
    set_prop_cached('sub-scale', effective_main_scale(), 'number')
    if has_real_sec then
        set_prop_cached('secondary-sub-scale', effective_secondary_scale(), 'number')
    end
    set_prop_cached('sub-color', format_argb(cfg.color, cfg.opacity), 'string')
    set_prop_cached('sub-border-size', cfg.borderSize, 'number')
    set_prop_cached('sub-shadow-offset', cfg.shadowOffset, 'number')
    if cfg.bgOpacity > 0.01 then
        set_prop_cached('sub-border-style', 'background-box', 'string')
        set_prop_cached('sub-back-color', format_argb('#000000', cfg.bgOpacity), 'string')
    else
        set_prop_cached('sub-border-style', 'outline-and-shadow', 'string')
        set_prop_cached('sub-back-color', '#80000000', 'string')
    end
    set_prop_cached('sub-bold', cfg.bold, 'bool')
    set_prop_cached('sub-font', cfg.font ~= '' and cfg.font or INITIAL_SUB_FONT, 'string')
    set_prop_cached('sub-use-margins', cfg.useMargins, 'bool')
    set_prop_cached('sub-ass-force-margins', cfg.assForceMargins, 'bool')
    -- 仅当副字幕槽挂载的是真实次字幕时才同步 secondary-sub-ass-full-viewport，
    -- 避免关闭次字幕与弹幕轨切换之间产生双次视口重建震荡
    if has_real_sec then
        set_prop_cached('secondary-sub-ass-full-viewport', cfg.assForceMargins, 'bool')
    end
    set_prop_cached('stretch-image-subs-to-screen', cfg.stretchImageSubs, 'bool')
    applying_internal = false
    if include_pos ~= false or is_bottom_bilingual_active() then
        apply_positions_to_mpv(force)
    end
    sync_ass_margin_scaling()
end

-- ─────────────────────── 文案格式化助手 ───────────────────────

local function color_label(hex)
    local h = norm_hex(hex)
    for _, c in ipairs(COLOR_PRESETS) do
        if c.hex == h then return c.label end
    end
    return h
end

local function ass_mode_label(mode)
    for _, m in ipairs(ASS_MODE_PRESETS) do
        if m.val == mode then return m.label end
    end
    return tostring(mode or 'scale')
end

local function bg_label(alpha)
    if alpha <= 0.01 then return '无' end
    return string.format('%d%%', math.floor(alpha * 100 + 0.5))
end

local function delay_label()
    local d = mp.get_property_number('sub-delay') or 0
    if math.abs(d) < 0.05 then return '0.0s' end
    return string.format('%+.1fs', d)
end

local function sub_track_label(t)
    local parts = {}
    if t.title and t.title ~= '' then parts[#parts + 1] = t.title end
    if t.lang and t.lang ~= '' and (not t.title or not t.title:lower():find(t.lang:lower(), 1, true)) then
        parts[#parts + 1] = t.lang:upper()
    end
    if t.codec and t.codec ~= '' then parts[#parts + 1] = t.codec:upper() end
    if #parts == 0 then return '轨 ' .. tostring(t.id) end
    return table.concat(parts, ' ')
end

local function secondary_layout_short(layout)
    for _, item in ipairs(SECONDARY_LAYOUT_PRESETS) do
        if item.val == layout then return item.short end
    end
    return '顶/底黑边'
end

local function secondary_summary()
    local tr = active_secondary_sub_track()
    if not tr then return '关' end
    return sub_track_label(tr) .. ' ' .. secondary_layout_short(cfg.secondaryLayout)
end

local function secondary_gap_label(gap)
    for _, item in ipairs(SECONDARY_GAP_PRESETS) do
        if item.val == gap then return item.label end
    end
    return '标准'
end

local function ass_style_notice(base_msg)
    if is_current_track_ass() and cfg.assOverride ~= 'force' and cfg.assOverride ~= 'strip' then
        return base_msg .. '（ASS 需切至「强制自定义样式」覆写原色）'
    end
    return base_msg
end

-- ─────────────────────── 菜单构造（双皮肤通用） ───────────────────────

local function m_act(title, hint, op, arg1, arg2, active, keep_open, sep)
    local cmd = { 'script-message-to', SCRIPT, 'act', op }
    if arg1 ~= nil then cmd[#cmd + 1] = tostring(arg1) end
    if arg2 ~= nil then cmd[#cmd + 1] = tostring(arg2) end
    return {
        title = title,
        hint = hint,
        value = cmd,
        selected = active == true,
        active = active == true,
        keep_open = keep_open ~= false,
        sep = sep == true,
    }
end

local function build_scale_items()
    local items = {}
    items[#items + 1] = m_act('字号 +25%', string.format('当前 %d%%', math.floor(cfg.scale * 100 + 0.5)), 'step_scale', '0.25')
    items[#items + 1] = m_act('字号 -25%', nil, 'step_scale', '-0.25')
    items[#items + 1] = m_act('字号 +10%', nil, 'step_scale', '0.10')
    items[#items + 1] = m_act('字号 -10%', nil, 'step_scale', '-0.10')
    items[#items + 1] = m_act('微调 +5%', nil, 'step_scale', '0.05')
    items[#items + 1] = m_act('微调 -5%', nil, 'step_scale', '-0.05')
    items[#items + 1] = m_act('重置为 100%', nil, 'set_scale', '1.0', nil, math.abs(cfg.scale - 1.0) < 0.01)
    for _, p in ipairs(SCALE_PRESETS) do
        items[#items + 1] = m_act(p.label, nil, 'set_scale', string.format('%.2f', p.val), nil,
            math.abs(cfg.scale - p.val) < 0.026)
    end
    return items
end

local function build_pos_items()
    local items = {}
    items[#items + 1] = m_act('上移 2', string.format('当前 %d', cfg.pos), 'step_pos', '-2')
    items[#items + 1] = m_act('下移 2', nil, 'step_pos', '2')
    items[#items + 1] = m_act('上移 5', nil, 'step_pos', '-5')
    items[#items + 1] = m_act('下移 5', nil, 'step_pos', '5')
    for _, p in ipairs(POS_PRESETS) do
        items[#items + 1] = m_act(p.label, nil, 'set_pos', tostring(p.val), nil, cfg.pos == p.val)
    end
    return items
end

local function build_delay_items()
    local items = {}
    local cur = delay_label()
    items[#items + 1] = m_act('延后 +0.1 秒', '当前 ' .. cur, 'step_delay', '0.1')
    items[#items + 1] = m_act('提前 -0.1 秒', nil, 'step_delay', '-0.1')
    items[#items + 1] = m_act('延后 +0.5 秒', nil, 'step_delay', '0.5')
    items[#items + 1] = m_act('提前 -0.5 秒', nil, 'step_delay', '-0.5')
    items[#items + 1] = m_act('延后 +1.0 秒', nil, 'step_delay', '1.0')
    items[#items + 1] = m_act('提前 -1.0 秒', nil, 'step_delay', '-1.0')
    items[#items + 1] = m_act('时间偏移归零', nil, 'set_delay', '0', nil, cur == '0.0s', true, true)
    items[#items + 1] = m_act('字幕自动对轴', '按音频校准', 'tool', 'autosubsync', nil, false, false)
    return items
end

local function build_color_opacity_items()
    local items = {}
    for _, c in ipairs(COLOR_PRESETS) do
        items[#items + 1] = m_act('颜色：' .. c.label, c.hex, 'set_color', c.hex, nil, cfg.color == c.hex)
    end
    for _, o in ipairs(OPACITY_PRESETS) do
        items[#items + 1] = m_act('不透明度：' .. o.label, nil, 'set_opacity', string.format('%.2f', o.val), nil,
            math.abs(cfg.opacity - o.val) < 0.03)
    end
    return items
end

local function build_stroke_bg_items()
    local items = {}
    for _, b in ipairs(BORDER_PRESETS) do
        items[#items + 1] = m_act('描边：' .. b.label, nil, 'set_border', string.format('%.1f', b.val), nil,
            math.abs(cfg.borderSize - b.val) < 0.15)
    end
    for _, s in ipairs(SHADOW_PRESETS) do
        items[#items + 1] = m_act('阴影：' .. s.label, nil, 'set_shadow', string.format('%.1f', s.val), nil,
            math.abs(cfg.shadowOffset - s.val) < 0.15)
    end
    for _, b in ipairs(BG_PRESETS) do
        items[#items + 1] = m_act('底框：' .. b.label, nil, 'set_bg', string.format('%.2f', b.val), nil,
            math.abs(cfg.bgOpacity - b.val) < 0.05)
    end
    return items
end

local function build_font_items()
    local items = {}
    items[#items + 1] = m_act('字体加粗', cfg.bold and '开' or '关', 'toggle', 'bold', nil, cfg.bold)
    for _, f in ipairs(FONT_PRESETS) do
        items[#items + 1] = m_act(f.label, nil, 'set_font', f.val, nil, cfg.font == f.val)
    end
    return items
end

local function build_ass_mode_items()
    local items = {}
    for _, m in ipairs(ASS_MODE_PRESETS) do
        items[#items + 1] = m_act(m.label, m.hint, 'set_ass_mode', m.val, nil, cfg.assOverride == m.val)
    end
    return items
end

local function build_secondary_items()
    local items = {}
    local active_sec = active_secondary_sub_track()
    local is_off = (active_sec == nil)
    items[#items + 1] = m_act('关闭次字幕', nil, 'set_secondary_sid', 'no', nil, is_off)
    local cur_id = active_sec and active_sec.id or nil
    for _, t in ipairs(mp.get_property_native('track-list') or {}) do
        if t.type == 'sub' and not is_danmaku_track(t) then
            items[#items + 1] = m_act(
                sub_track_label(t),
                t.external and '外挂' or ('轨 #' .. tostring(t.id)),
                'set_secondary_sid',
                tostring(t.id),
                nil,
                cur_id == t.id
            )
        end
    end
    for i, l in ipairs(SECONDARY_LAYOUT_PRESETS) do
        items[#items + 1] = m_act(
            '双语布局：' .. l.label,
            l.hint,
            'set_secondary_layout',
            l.val,
            nil,
            cfg.secondaryLayout == l.val,
            true,
            i == 1
        )
    end
    if cfg.secondaryLayout == 'bottom' or cfg.secondaryLayout == 'bottom_above' then
        for i, g in ipairs(SECONDARY_GAP_PRESETS) do
            items[#items + 1] = m_act(
                '双语行距：' .. g.label,
                g.hint,
                'set_secondary_gap',
                g.val,
                nil,
                cfg.secondaryGap == g.val,
                true,
                i == 1
            )
        end
    end
    for i, s in ipairs(SECONDARY_SCALE_PRESETS) do
        items[#items + 1] = m_act(
            '次字幕比例：' .. s.label,
            nil,
            'set_secondary_scale',
            string.format('%.2f', s.val),
            nil,
            math.abs(cfg.secondaryScale - s.val) < 0.03,
            true,
            i == 1
        )
    end
    if cfg.secondaryLayout == 'top' then
        for i, p in ipairs(SECONDARY_POS_PRESETS) do
            items[#items + 1] = m_act(
                '顶部位置：' .. p.label,
                nil,
                'set_secondary_pos',
                tostring(p.val),
                nil,
                cfg.secondaryPos == p.val,
                true,
                i == 1
            )
        end
    end
    return items
end

local function build_advanced_items()
    local vis = mp.get_property_bool('sub-visibility', true)
    return {
        m_act('显示字幕', vis and '显示中' or '已隐藏', 'toggle', 'visibility', nil, vis),
        m_act('SRT 字幕输出到黑边', cfg.useMargins and '开' or '关', 'toggle', 'useMargins', nil, cfg.useMargins, true, true),
        m_act('ASS 字幕输出到黑边', cfg.assForceMargins and '开' or '关', 'toggle', 'assForceMargins', nil, cfg.assForceMargins),
        m_act('PGS 字幕输出到黑边', cfg.stretchImageSubs and '开' or '关', 'toggle', 'stretchImageSubs', nil, cfg.stretchImageSubs),
        m_act('PGS 4K 原像素锐利', cfg.pgsNativeSharp and '开' or '关', 'toggle', 'pgsNativeSharp', nil, cfg.pgsNativeSharp),
        m_act('PGS 亮度：自动', 'HDR 自适应', 'pgs_mode', 'auto', nil, false, true, true),
        m_act('PGS 亮度：跟随视频峰值', nil, 'pgs_mode', 'video'),
        m_act('PGS 亮度：203 nits', '标准', 'pgs_nits', '203'),
        m_act('PGS 亮度：300 nits', '明亮', 'pgs_nits', '300'),
        m_act('字幕行列表跳转', nil, 'tool', 'subtitle_lines', nil, false, false, true),
        m_act('导出当前字幕', nil, 'tool', 'sub_export', nil, false, false),
    }
end

local function build_main_menu_props(anchor, push_back)
    local pct = string.format('%d%%', math.floor(cfg.scale * 100 + 0.5))
    local color_hint = string.format('%s %d%%',
        color_label(cfg.color):gsub('（默认）', ''),
        math.floor(cfg.opacity * 100 + 0.5))
    local stroke_hint = cfg.bgOpacity > 0.01
        and ('底框 ' .. bg_label(cfg.bgOpacity))
        or string.format('描边 %.1f', cfg.borderSize)
    local font_hint = (cfg.font ~= '' and cfg.font or '默认') .. (cfg.bold and ' 粗体' or '')
    return {
        type = MENU_TYPE,
        title = '字幕调节',
        anchor = anchor or last_main_anchor or 'sub_settings',
        push_back = push_back == true,
        items = {
            m_act('字号放大 +10%', pct, 'step_scale', '0.10'),
            m_act('字号缩小 -10%', nil, 'step_scale', '-0.10'),
            { title = '字号预设（50%~500%）', hint = pct, sep = true, items = build_scale_items() },
            { title = '垂直位置', hint = tostring(cfg.pos), items = build_pos_items() },
            { title = '时间偏移', hint = delay_label(), items = build_delay_items() },
            { title = '颜色与透明度', hint = color_hint, sep = true, items = build_color_opacity_items() },
            { title = '描边、阴影与底框', hint = stroke_hint, items = build_stroke_bg_items() },
            { title = '字体与加粗', hint = font_hint, items = build_font_items() },
            { title = 'ASS 渲染模式', hint = ass_mode_label(cfg.assOverride), items = build_ass_mode_items() },
            { title = '次字幕（双语）', hint = secondary_summary(), sep = true, items = build_secondary_items() },
            { title = '黑边与字幕工具', items = build_advanced_items() },
            m_act('恢复默认字幕设置', nil, 'reset_all', nil, nil, false, true, true),
        },
    }
end

local function build_secondary_menu_props(push_back)
    return {
        type = SECONDARY_MENU_TYPE,
        title = '次字幕（双语）',
        anchor = 'sub_track',
        push_back = push_back == true,
        items = build_secondary_items(),
    }
end

local function push_menu(props, is_update)
    local json = utils.format_json(props)
    if skin_is_glass() then
        mp.commandv('script-message-to', 'modernz', is_update and 'update-menu-json' or 'open-menu-json', json)
    else
        mp.commandv('script-message-to', 'uosc', is_update and 'update-menu' or 'open-menu', json)
    end
end

local function refresh_open_menus()
    push_menu(build_main_menu_props(), true)
    push_menu(build_secondary_menu_props(), true)
end

-- ─────────────────────── 动作执行 ───────────────────────

local function handle_action(op, arg1, arg2)
    if op == 'step_scale' then
        local d = tonumber(arg1) or 0
        cfg.scale = clamp(round_step(cfg.scale + d, 0.05), SCALE_MIN, SCALE_MAX)
        apply_all_to_mpv(false)
        save_persisted()
        toast(string.format('字幕字号：%d%%', math.floor(cfg.scale * 100 + 0.5)))
    elseif op == 'set_scale' then
        cfg.scale = clamp(round_step(tonumber(arg1) or 1.0, 0.05), SCALE_MIN, SCALE_MAX)
        apply_all_to_mpv(false)
        save_persisted()
        toast(string.format('字幕字号：%d%%', math.floor(cfg.scale * 100 + 0.5)))
    elseif op == 'step_pos' then
        local d = tonumber(arg1) or 0
        cfg.pos = math.floor(clamp(cfg.pos + d, 0, POS_MAX) + 0.5)
        apply_positions_to_mpv()
        save_persisted()
        toast(string.format('字幕位置：%d', cfg.pos))
    elseif op == 'set_pos' then
        cfg.pos = math.floor(clamp(tonumber(arg1) or 100, 0, POS_MAX) + 0.5)
        apply_positions_to_mpv()
        save_persisted()
        toast(string.format('字幕位置：%d', cfg.pos))
    elseif op == 'step_delay' then
        local d = tonumber(arg1) or 0
        mp.commandv('no-osd', 'add', 'sub-delay', tostring(d))
        local cur = mp.get_property_number('sub-delay') or 0
        if math.abs(cur) < 0.05 then
            toast('字幕延迟：已对齐')
        else
            toast(string.format('字幕延迟：%+.1f 秒', cur))
        end
    elseif op == 'set_delay' then
        local v = tonumber(arg1) or 0
        mp.commandv('no-osd', 'set', 'sub-delay', tostring(v))
        toast(math.abs(v) < 0.05 and '字幕延迟：已归零' or string.format('字幕延迟：%+.1f 秒', v))
    elseif op == 'set_color' then
        cfg.color = norm_hex(arg1)
        apply_all_to_mpv(false)
        save_persisted()
        toast(ass_style_notice('字幕颜色：' .. color_label(cfg.color)))
    elseif op == 'set_opacity' then
        cfg.opacity = clamp(round_step(tonumber(arg1) or 1.0, 0.05), 0.4, 1.0)
        apply_all_to_mpv(false)
        save_persisted()
        toast(ass_style_notice(string.format('字幕不透明度：%d%%', math.floor(cfg.opacity * 100 + 0.5))))
    elseif op == 'set_border' then
        cfg.borderSize = clamp(round_step(tonumber(arg1) or 2.6, 0.1), 0.0, 6.0)
        apply_all_to_mpv(false)
        save_persisted()
        toast(ass_style_notice(string.format('字幕描边：%.1f', cfg.borderSize)))
    elseif op == 'set_shadow' then
        cfg.shadowOffset = clamp(round_step(tonumber(arg1) or 1.5, 0.1), 0.0, 5.0)
        apply_all_to_mpv(false)
        save_persisted()
        toast(ass_style_notice(string.format('字幕阴影：%.1f', cfg.shadowOffset)))
    elseif op == 'set_bg' then
        cfg.bgOpacity = clamp(round_step(tonumber(arg1) or 0.0, 0.01), 0.0, 1.0)
        apply_all_to_mpv(false)
        save_persisted()
        toast(ass_style_notice('字幕底框：' .. bg_label(cfg.bgOpacity)))
    elseif op == 'set_font' then
        cfg.font = trim(arg1 or '')
        apply_all_to_mpv(false)
        save_persisted()
        toast(ass_style_notice('字幕字体：' .. (cfg.font ~= '' and cfg.font or '默认')))
    elseif op == 'set_ass_mode' then
        cfg.assOverride = norm_ass_mode(arg1)
        apply_all_to_mpv(false)
        save_persisted()
        toast('ASS 渲染模式：' .. ass_mode_label(cfg.assOverride))
    elseif op == 'set_secondary_sid' then
        local v = tostring(arg1 or 'no')
        pcall(function() mp.set_property('secondary-sid', v) end)
        apply_all_to_mpv(true)
        toast(v == 'no' and '已关闭次字幕' or ('次字幕已切换：' .. secondary_summary()))
    elseif op == 'set_secondary_layout' then
        cfg.secondaryLayout = norm_secondary_layout(arg1)
        apply_all_to_mpv(true)
        save_persisted()
        toast('双语布局：' .. secondary_layout_short(cfg.secondaryLayout))
    elseif op == 'set_secondary_gap' then
        cfg.secondaryGap = norm_secondary_gap(arg1)
        apply_positions_to_mpv()
        save_persisted()
        toast('双语行距：' .. secondary_gap_label(cfg.secondaryGap))
    elseif op == 'set_secondary_scale' then
        cfg.secondaryScale = clamp(round_step(tonumber(arg1) or 0.85, 0.05), SEC_SCALE_MIN, SEC_SCALE_MAX)
        apply_all_to_mpv(true)
        save_persisted()
        toast(string.format('次字幕比例：%d%%', math.floor(cfg.secondaryScale * 100 + 0.5)))
    elseif op == 'set_secondary_pos' then
        cfg.secondaryPos = math.floor(clamp(tonumber(arg1) or 0, 0, 100) + 0.5)
        apply_positions_to_mpv()
        save_persisted()
        toast(string.format('次字幕顶部位置：%d', cfg.secondaryPos))
    elseif op == 'toggle' then
        if arg1 == 'bold' then
            cfg.bold = not cfg.bold
            apply_all_to_mpv(false)
            save_persisted()
            toast(ass_style_notice('字幕加粗：' .. (cfg.bold and '开' or '关')))
        elseif arg1 == 'visibility' then
            local next_v = not mp.get_property_bool('sub-visibility', true)
            pcall(function() mp.set_property_bool('sub-visibility', next_v) end)
            toast(next_v and '字幕已显示' or '字幕已隐藏')
        elseif arg1 == 'useMargins' then
            cfg.useMargins = not cfg.useMargins
            apply_all_to_mpv(true)
            save_persisted()
            toast('SRT 字幕输出到黑边：' .. (cfg.useMargins and '开' or '关'))
        elseif arg1 == 'assForceMargins' then
            cfg.assForceMargins = not cfg.assForceMargins
            apply_all_to_mpv(true)
            save_persisted()
            toast('ASS 字幕输出到黑边：' .. (cfg.assForceMargins and '开' or '关'))
        elseif arg1 == 'stretchImageSubs' then
            cfg.stretchImageSubs = not cfg.stretchImageSubs
            apply_all_to_mpv(true)
            save_persisted()
            toast('PGS 字幕输出到黑边：' .. (cfg.stretchImageSubs and '开' or '关'))
        elseif arg1 == 'pgsNativeSharp' then
            cfg.pgsNativeSharp = not cfg.pgsNativeSharp
            apply_all_to_mpv(true)
            save_persisted()
            toast('PGS 4K 原像素锐利：' .. (cfg.pgsNativeSharp and '开（1:1 点对点）' or '关（放大显示）'))
        elseif arg1 == 'force_override' then
            cfg.assOverride = (cfg.assOverride == 'force') and 'scale' or 'force'
            apply_all_to_mpv(false)
            save_persisted()
            toast('强制自定义样式：' .. (cfg.assOverride == 'force' and '开' or '关（恢复智能缩放）'))
        end
    elseif op == 'cycle_ass_mode' then
        local order = { 'scale', 'no', 'force', 'strip' }
        local next_mode = 'scale'
        for i, m in ipairs(order) do
            if m == cfg.assOverride then
                next_mode = order[(i % #order) + 1]
                break
            end
        end
        cfg.assOverride = next_mode
        apply_all_to_mpv(false)
        save_persisted()
        toast('ASS 渲染模式：' .. ass_mode_label(cfg.assOverride))
    elseif op == 'pgs_mode' then
        mp.commandv('script-message-to', 'image_subs_brightness', 'set-mode', tostring(arg1 or 'auto'))
    elseif op == 'pgs_nits' then
        mp.commandv('script-message-to', 'image_subs_brightness', 'set', tostring(arg1 or '203'))
    elseif op == 'tool' then
        if arg1 == 'autosubsync' then
            mp.commandv('script-message-to', 'autosubsync', 'autosubsync-menu')
        elseif arg1 == 'subtitle_lines' then
            mp.commandv('script-message-to', 'uosc_subtitle_lines', 'open')
        elseif arg1 == 'sub_export' then
            mp.commandv('script-message-to', 'sub_export', 'export-selected-subtitles')
        end
        return
    elseif op == 'reset_all' then
        cfg = sanitize(DEFAULTS)
        mp.commandv('no-osd', 'set', 'sub-delay', '0')
        pcall(function() mp.set_property_bool('sub-visibility', true) end)
        apply_all_to_mpv(true)
        save_persisted()
        toast('字幕设置已恢复默认')
    end
    refresh_open_menus()
end

-- ─────────────────────── 属性同步与生命周期 ───────────────────────

-- 声明本脚本全权统一管理主/次字幕垂直位置与 OSC 底栏联动，阻止 modernz 单独抢写 sub-pos 引发错位叠字
pcall(function() mp.set_property('user-data/anibox/sub-pos-managed', 'yes') end)

local migrated_on_load = false
cfg, migrated_on_load = load_persisted()
if migrated_on_load then
    save_persisted()
end
apply_all_to_mpv(true)

mp.observe_property('sid', 'string', function()
    apply_scales_to_mpv()
    apply_positions_to_mpv()
    sync_ass_margin_scaling()
    schedule_ass_rechecks()
end)

mp.observe_property('secondary-sid', 'string', function()
    apply_all_to_mpv(true)
    refresh_open_menus()
end)

-- 窗口缩放 / 全屏切换 / 黑边比例变化时，即时同步 PGS 锐度补偿与黑边落位
mp.observe_property('osd-dimensions', 'native', function()
    apply_scales_to_mpv()
    apply_positions_to_mpv()
end)

mp.observe_property('fullscreen', 'bool', function()
    apply_scales_to_mpv()
    apply_positions_to_mpv()
end)

-- 联动 modernz 顶/底控制栏显隐：顶/底栏弹出时主/次字幕同步原子避让，收起后立即回落纯黑边；
-- 无活跃字幕时不改 sub-pos；原生弹幕占用副字幕槽时增加 180ms 防抖合并，防止鼠标轻晃反复
-- 改写 sub-pos 触发 mpv sub/ass 重建 4K secondary ASS viewport 冲刷字形缓存造成慢帧。
mp.observe_property('user-data/osc/margins', 'native', function(_, val)
    local next_t = (type(val) == 'table' and tonumber(val.t)) or 0
    local next_b = (type(val) == 'table' and tonumber(val.b)) or 0
    if next_t < 0 then next_t = 0 end
    if next_b < 0 then next_b = 0 end
    if math.abs(next_t - osc_top_margin) < 0.002 and math.abs(next_b - osc_bottom_margin) < 0.002 then return end
    osc_top_margin = next_t
    osc_bottom_margin = next_b
    if osc_sync_timer then
        osc_sync_timer:kill()
        osc_sync_timer = nil
    end
    if not active_sub_track() and not has_active_secondary_sub() then return end
    if is_danmaku_using_secondary() and not is_bottom_bilingual_active() then
        osc_sync_timer = mp.add_timeout(0.18, function()
            osc_sync_timer = nil
            apply_positions_to_mpv()
        end)
    else
        apply_positions_to_mpv()
    end
end)

-- 兜底防冲突：一旦外部脚本（如旧版 OSC）误改 sub-pos 导致偏离双语安全位，立即自动纠正回原位
mp.observe_property('sub-pos', 'number', function(_, val)
    if applying_internal or val == nil then return end
    if not is_bottom_bilingual_active() then return end
    local want_main = compute_effective_positions()
    if math.abs(val - want_main) >= 1 then
        apply_positions_to_mpv(true)
    end
end)

mp.observe_property('sub-ass-extradata', 'string', function(_, val)
    sync_ass_margin_scaling(val)
end)

mp.observe_property('sub-scale', 'number', function(_, val)
    if applying_internal or not val then return end
    local comp = image_sub_scale_comp(active_sub_track())
    local raw_scale = (comp > 0.01) and (val / comp) or val
    local snapped = clamp(round_step(raw_scale, 0.05), SCALE_MIN, SCALE_MAX)
    if math.abs(snapped - cfg.scale) >= 0.005 then
        cfg.scale = snapped
        apply_scales_to_mpv()
        if is_bottom_bilingual_active() then
            apply_positions_to_mpv()
        end
        schedule_save()
    end
    sync_ass_margin_scaling()
end)

mp.observe_property('sub-ass-override', 'string', function(_, val)
    if applying_internal or not val then return end
    local norm = norm_ass_mode(val)
    if norm ~= cfg.assOverride then
        cfg.assOverride = norm
        schedule_save()
    end
    sync_ass_margin_scaling()
end)

mp.register_event('file-loaded', function()
    last_ass_overrides = ''
    apply_all_to_mpv(true, true)
    schedule_ass_rechecks()
end)

mp.register_event('playback-restart', function()
    sync_ass_margin_scaling()
end)

mp.register_event('end-file', function()
    cancel_rechecks()
    set_ass_overrides_if_changed('')
end)

-- ─────────────────────── 脚本消息端点 ───────────────────────

local function open_main_menu(anchor, push_back)
    if anchor and anchor ~= '' then
        last_main_anchor = anchor
    end
    push_menu(build_main_menu_props(last_main_anchor, push_back), false)
end

mp.register_script_message('open-menu', function(anchor, push_flag)
    open_main_menu(anchor or 'sub_track', push_flag == 'back')
end)

-- 供 modernz 底部控件栏「字幕调节」按钮（sub_settings）悬停即弹对接
mp.register_script_message('open-subtitle-menu', function(anchor)
    open_main_menu(anchor or 'sub_settings', false)
end)

mp.register_script_message('open-secondary-menu', function(push_flag)
    push_menu(build_secondary_menu_props(push_flag == 'back'), false)
end)

mp.register_script_message('act', function(op, arg1, arg2)
    handle_action(op, arg1, arg2)
end)

-- 供桌面端主应用「设置 > 字幕」保存后经 IPC 实时热重载
mp.register_script_message('reload-config', function()
    local reloaded, did_migrate = load_persisted()
    cfg = reloaded
    if did_migrate then save_persisted() end
    apply_all_to_mpv(true, true)
    refresh_open_menus()
    msg.info('[anibox_subtitle] 已热重载字幕配置')
end)

msg.info(string.format('[anibox_subtitle] 已加载 (v%d, scale=%.2f, pos=%d, layout=%s, secScale=%.2f, margins=%s/%s/%s)',
    cfg.schemaVersion, cfg.scale, cfg.pos, cfg.secondaryLayout, cfg.secondaryScale,
    tostring(cfg.useMargins), tostring(cfg.assForceMargins), tostring(cfg.stretchImageSubs)))
