-- fntv_perf_guard.lua
-- AniBox · 运行期严重掉帧自动降级守卫
-- ─────────────────────────────────────────────────────────────────────
-- 目的：
--   即使硬件静态识别为 balanced/quality（例如弱驱动、核显跑 4K HEVC 10-bit 软解、
--   或笔记本插电策略切到省电模式），只要在正常 1x 播放期间检测到连续严重掉帧，
--   立刻把当前会话的渲染参数降级为最轻量配置（零重启、立即止卡）：
--     deband=no / icc-profile-auto=no / hdr-compute-peak=no /
--     scale=bilinear / dscale=bilinear / cscale=bilinear
--   仅在连续 2 个采样周期（4s）都出现高丢帧率时触发，跳过起播缓冲期与拖动冷却期，
--   避免误杀正常片源。

local mp = require 'mp'
local msg = require 'mp.msg'
local opt = require 'mp.options'

local opts = {
    enabled = 'yes',
    tier = 'balanced',
    interval = 2.0,
    start_delay = 6.0,
    seek_cooldown = 4.0,
    drop_threshold = 12, -- 单周期（2s）新增掉帧 >= 12 帧（24fps 下 >=25% 掉帧）
    bad_samples_needed = 2,
}
opt.read_options(opts, 'fntv_perf_guard')

if opts.enabled ~= 'yes' then return end

local state = {
    downgraded = false,
    timer = nil,
    prev_drops = nil,
    bad_streak = 0,
    ignore_until = 0,
}

local function notify(text)
    pcall(function()
        mp.commandv('script-message-to', 'fntv_status_stack', 'flash', 'perf_guard', text, '4500')
    end)
end

local function has_user_shaders()
    local cur = tostring(mp.get_property('glsl-shaders') or '')
    if cur == '' then return false end
    for entry in cur:gmatch('[^;]+') do
        local low = entry:gsub('\\', '/'):lower()
        if entry ~= ''
            and not low:match('modernz%-glass%.glsl$')
            and not low:match('menu%-liquid%-glass%.glsl$') then
            return true
        end
    end
    return false
end

local function is_already_lightweight()
    if has_user_shaders() then return false end
    local deband = mp.get_property_bool('deband', false)
    local icc = mp.get_property_bool('icc-profile-auto', false)
    local peak = mp.get_property_bool('hdr-compute-peak', false)
    local scale = tostring(mp.get_property('scale') or '')
    local cscale = tostring(mp.get_property('cscale') or '')
    return (not deband) and (not icc) and (not peak)
        and (scale == 'bilinear' or scale == 'fast_bilinear')
        and (cscale == 'bilinear' or cscale == 'fast_bilinear')
end

local function downgrade_now(delta)
    state.downgraded = true
    if state.timer then
        state.timer:kill()
        state.timer = nil
    end
    local had_shaders = has_user_shaders()
    if is_already_lightweight() then
        msg.info(string.format('[perf_guard] 持续掉帧(+%d)，当前已是轻量渲染配置，跳过降级', delta))
        return
    end
    if had_shaders then
        -- 临时清空当前会话的用户着色器（不覆盖 anibox-shaders.conf 持久化设置）
        pcall(function() mp.commandv('script-message-to', 'fntv_shader', 'temp-clear') end)
        pcall(function() mp.set_property('glsl-shaders', '') end)
    end
    pcall(function() mp.set_property_bool('deband', false) end)
    pcall(function() mp.set_property_bool('icc-profile-auto', false) end)
    pcall(function() mp.set_property_bool('hdr-compute-peak', false) end)
    pcall(function() mp.set_property('scale', 'bilinear') end)
    pcall(function() mp.set_property('dscale', 'bilinear') end)
    pcall(function() mp.set_property('cscale', 'bilinear') end)
    msg.warn(string.format(
        '[perf_guard] 检测到连续严重掉帧（2s 新增 +%d 帧，tier=%s，cleared_shaders=%s），已自动降级为流畅渲染',
        delta, tostring(opts.tier), tostring(had_shaders)
    ))
    notify(had_shaders
        and '检测到画面掉帧，已临时关闭着色器并降级为流畅渲染'
        or '检测到画面掉帧，已自动降级为流畅渲染')
end

local function tick()
    if state.downgraded then return end
    local now = mp.get_time()
    if now < state.ignore_until then
        state.prev_drops = nil
        state.bad_streak = 0
        return
    end
    if mp.get_property_bool('pause', true)
        or mp.get_property_bool('paused-for-cache', false)
        or mp.get_property_bool('eof-reached', false)
        or mp.get_property_bool('idle-active', true) then
        state.prev_drops = nil
        state.bad_streak = 0
        return
    end
    local speed = mp.get_property_number('speed', 1.0) or 1.0
    if math.abs(speed - 1.0) > 0.05 then
        state.prev_drops = nil
        state.bad_streak = 0
        return
    end

    local drops = mp.get_property_number('frame-drop-count', 0) or 0
    if state.prev_drops == nil then
        state.prev_drops = drops
        return
    end
    local delta = drops - state.prev_drops
    state.prev_drops = drops
    if delta < 0 then
        state.bad_streak = 0
        return
    end
    if delta >= opts.drop_threshold then
        state.bad_streak = state.bad_streak + 1
        if state.bad_streak >= opts.bad_samples_needed then
            downgrade_now(delta)
        end
    else
        state.bad_streak = 0
    end
end

local function reset_for_file()
    state.downgraded = false
    state.prev_drops = nil
    state.bad_streak = 0
    state.ignore_until = mp.get_time() + opts.start_delay
    if state.timer then
        state.timer:kill()
        state.timer = nil
    end
    state.timer = mp.add_periodic_timer(opts.interval, tick)
end

mp.register_event('file-loaded', reset_for_file)
mp.register_event('seek', function()
    state.prev_drops = nil
    state.bad_streak = 0
    state.ignore_until = mp.get_time() + opts.seek_cooldown
end)
mp.register_event('end-file', function()
    if state.timer then
        state.timer:kill()
        state.timer = nil
    end
end)
