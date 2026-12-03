#!/usr/bin/env node
/**
 * [lc-2660] 构建期补丁：为 smart_skip 增加「识别到片头/片尾直接自动跳过」设置项。
 *
 * 改动三个上游脚本（均位于 third_party/fntv-mpv/portable_config/scripts/smart_skip/）：
 *   1. options.lua：新增持久化开关 `auto_skip = false`（mutils.save_options 自动读写
 *      script-opts/smart_skip.conf 的 `auto_skip=yes|no`）。
 *   2. main.lua：新增 `try_auto_skip()` —— 仅当总开关 enabled 与 auto_skip 均开启、
 *      非暂停播放态、非试跳校准保护期内、且播放进度真正进入真实识别区间 [s, e - ε] 时
 *      直接绝对跳转到终点 e，置位 intro_done/outro_done（每集一次，允许用户回拖重看），
 *      并显示 OSD 提示。绝不使用提前量 lead 或时间窗口 window，避免误切片头前的正剧前情。
 *   3. menu.lua：在 uosc 原生菜单与 ModernGlass/透明悬浮（clear/glass）弹窗菜单的总开关下方
 *      同步增加「识别到直接自动跳过」开关项（开启自动跳过时若总开关关闭则联动开启总开关，
 *      防呆避免「开了自动跳过却不生效」），同步动态说明文案，并在试跳校准时设 5 秒保护期。
 *
 * third_party/ 不入库，CI 每次拉配置包覆盖，因此走构建期幂等补丁并挂入 stage-bundle-resources.mjs。
 */
import fs from "node:fs";
import path from "node:path";
import url from "node:url";

const root = path.resolve(path.dirname(url.fileURLToPath(import.meta.url)), "..");
const SMART_SKIP_DIR = path.join(
  root,
  "third_party",
  "fntv-mpv",
  "portable_config",
  "scripts",
  "smart_skip"
);

const MARKER = "[lc-2660]";

function replaceUnique(text, edits, label) {
  if (text.includes(MARKER)) {
    return { changed: false, text };
  }
  const crlf = text.includes("\r\n");
  const fix = (s) => (crlf ? s.replace(/\r?\n/g, "\r\n") : s.replace(/\r\n/g, "\n"));
  let out = text;
  for (const e of edits) {
    const from = fix(e.from);
    const first = out.indexOf(from);
    if (first < 0) {
      throw new Error(`${label}：找不到靶串（${e.name}），上游结构可能已变化`);
    }
    if (first !== out.lastIndexOf(from)) {
      throw new Error(`${label}：靶串不唯一（${e.name}），拒绝模糊替换`);
    }
    out = out.slice(0, first) + fix(e.to) + out.slice(first + from.length);
  }
  return { changed: true, text: out };
}

export function patchOptionsText(text) {
  return replaceUnique(
    text,
    [
      {
        name: "opts 新增 auto_skip 持久化开关",
        from: `    enabled = true,
    detect_mode = DETECT_MODE.AUTO, -- auto, chapter, manual, silence`,
        to: `    enabled = true,
    -- [lc-2660] 识别到片头/片尾区间后是否直接自动跳过（false=弹出按钮点击跳过，true=进入区间自动跳过）
    auto_skip = false,
    detect_mode = DETECT_MODE.AUTO, -- auto, chapter, manual, silence`,
      },
    ],
    "smart_skip/options.lua"
  );
}

export function patchMainText(text) {
  return replaceUnique(
    text,
    [
      {
        name: "skip_shared 初始化 suppress_auto_until 保护期字段",
        from: `    skip_shared = { gen = 0, source = nil, have_intro = false, have_outro = false,
                    intro_done = false, outro_done = false }`,
        to: `    -- [lc-2660] suppress_auto_until：试跳校准时短暂抑制自动跳过，避免刚试跳到片尾起点立刻被弹走
    skip_shared = { gen = 0, source = nil, have_intro = false, have_outro = false,
                    intro_done = false, outro_done = false, suppress_auto_until = 0 }`,
      },
      {
        name: "update_skip_button 前插入 try_auto_skip 并在进入真实区间时触发自动跳过",
        from: `local function update_skip_button(curr_pos, result)
    local show, label, target, seg_len = false, "", 0, 0
    local dur = mutils.dur() or 0
    -- [lc-1293] 硬门卫：该段必须有真实数据（人工/服务端/兜底来源写入的 opts.manual_*）。
    --   否则 AUTO 模式下章节检测的候选 + 时间窗口（片头开播 300s 内/片尾结束前 180s 内）
    --   会让「没设置、没数据」的片也弹出按钮（用户规则：没设置没数据一律不显示）。
    --   章节模式(CHAPTER)例外：章节是用户显式选定的数据源，本身即「数据」。
    --   [lc-1777] 章节名命中（*_by_title）同样例外：命名 OP/ED 的章节是本文件自带的
    --   权威元数据（不是位置猜测），属于「有数据」；位置推断的候选仍不放行。
    local chapters_are_source = (opts.detect_mode == DETECT_MODE.CHAPTER)
    if result and result.intro and not skip_state.intro_done
        and (chapters_are_source or result.intro_by_title or has_real_marks('intro')) then
        local s, e = result.intro[1], result.intro[2]
        local in_time_window = curr_pos <= mutils.window_for(opts, 'intro')
        local in_marks = curr_pos >= s - mutils.lead_for(opts) and curr_pos <= e - BUTTON_EPSILON
        -- [lc-1270] 整体必须满足「还没播过片头终点」：续播落在片头之后（如上次跳过片头后
        --  看到中段退出）时，时间窗口(位置≤N)不得再让按钮复活——片头在身后，按钮无意义。
        if (in_time_window or in_marks) and curr_pos <= e - BUTTON_EPSILON and e > s then
            show, label, target, seg_len = true, "跳过片头", e, e - s
        end
    end
    if not show and result and result.outro and not skip_state.outro_done
        and (chapters_are_source or result.outro_by_title or has_real_marks('outro')) then
        local s, e = result.outro[1], result.outro[2]
        local remain = (dur > 0) and (dur - curr_pos) or math.huge
        local in_time_window = remain <= mutils.window_for(opts, 'outro')
        local in_marks = curr_pos >= s - mutils.lead_for(opts) and curr_pos <= e - BUTTON_EPSILON
        if (in_time_window or in_marks) and e > s then
            show, label, target, seg_len = true, "跳过片尾", e, e - s
        end
    end`,
        to: `-- [lc-2660] 识别到片头/片尾后直接自动跳过（仅在进入真实识别区间 [s, e - ε] 时触发）。
-- 绝不使用时间窗口 window 或提前量 lead，避免把片头之前的正剧前情误切；
-- 暂停态与试跳校准保护期内不触发；每集每段仅触发一次，允许用户手动回拖重看。
local function try_auto_skip(kind, curr_pos, s, e, dur)
    if not opts.enabled or not opts.auto_skip then return false end
    if mp.get_property_bool("pause", false) then return false end
    if (skip_shared.suppress_auto_until or 0) > mp.get_time() then return false end
    if curr_pos < s or curr_pos > e - BUTTON_EPSILON or e <= s then return false end

    local target = e
    if dur > 0 and target > dur then target = dur end
    local skipped_sec = target - curr_pos
    if skipped_sec <= 0.5 then return false end

    if kind == "intro" then
        skip_state.intro_done = true
    else
        skip_state.outro_done = true
    end
    if skip_btn.active then
        skip_btn.active = false
        skip_btn.kind = nil
        skip_btn.seg_len = 0
        skip_btn.hover = false
        mp.set_property("user-data/smart-skip/button", "")
        hide_click_binding()
        draw_skip_button()
    end

    local label = (kind == "intro") and "跳过片头" or "跳过片尾"
    mp.commandv('seek', tostring(target), 'absolute+exact')
    mutils.show_message(string.format("⏭️ 已自动%s（跳过 %d 秒）", label, math.floor(skipped_sec + 0.5)), 2)
    msg.info(string.format("[lc-2660] 自动%s: %.1f → %.1f（区间 %.1f - %.1f，跳过 %.1f 秒）",
        label, curr_pos, target, s, e, skipped_sec))
    mp.set_property("user-data/smart-skip/last-auto-skip",
        string.format("%s:%.1f->%.1f", kind, curr_pos, target))
    return true
end

local function update_skip_button(curr_pos, result)
    local show, label, target, seg_len = false, "", 0, 0
    local dur = mutils.dur() or 0
    -- [lc-1293] 硬门卫：该段必须有真实数据（人工/服务端/兜底来源写入的 opts.manual_*）。
    --   否则 AUTO 模式下章节检测的候选 + 时间窗口（片头开播 300s 内/片尾结束前 180s 内）
    --   会让「没设置、没数据」的片也弹出按钮（用户规则：没设置没数据一律不显示）。
    --   章节模式(CHAPTER)例外：章节是用户显式选定的数据源，本身即「数据」。
    --   [lc-1777] 章节名命中（*_by_title）同样例外：命名 OP/ED 的章节是本文件自带的
    --   权威元数据（不是位置猜测），属于「有数据」；位置推断的候选仍不放行。
    local chapters_are_source = (opts.detect_mode == DETECT_MODE.CHAPTER)
    if result and result.intro and not skip_state.intro_done
        and (chapters_are_source or result.intro_by_title or has_real_marks('intro')) then
        local s, e = result.intro[1], result.intro[2]
        if try_auto_skip("intro", curr_pos, s, e, dur) then return end
        local in_time_window = curr_pos <= mutils.window_for(opts, 'intro')
        local in_marks = curr_pos >= s - mutils.lead_for(opts) and curr_pos <= e - BUTTON_EPSILON
        -- [lc-1270] 整体必须满足「还没播过片头终点」：续播落在片头之后（如上次跳过片头后
        --  看到中段退出）时，时间窗口(位置≤N)不得再让按钮复活——片头在身后，按钮无意义。
        if (in_time_window or in_marks) and curr_pos <= e - BUTTON_EPSILON and e > s then
            show, label, target, seg_len = true, "跳过片头", e, e - s
        end
    end
    if not show and result and result.outro and not skip_state.outro_done
        and (chapters_are_source or result.outro_by_title or has_real_marks('outro')) then
        local s, e = result.outro[1], result.outro[2]
        if try_auto_skip("outro", curr_pos, s, e, dur) then return end
        local remain = (dur > 0) and (dur - curr_pos) or math.huge
        local in_time_window = remain <= mutils.window_for(opts, 'outro')
        local in_marks = curr_pos >= s - mutils.lead_for(opts) and curr_pos <= e - BUTTON_EPSILON
        if (in_time_window or in_marks) and e > s then
            show, label, target, seg_len = true, "跳过片尾", e, e - s
        end
    end`,
      },
      {
        name: "换集重置 suppress_auto_until 与 last-auto-skip，并让 refresh 尊重总开关",
        from: `    skip_state.intro_done = false
    skip_state.outro_done = false
    -- 立即清空上一集的区间值：等待新数据期间不得用旧区间显示按钮（防跨集误跳）
    opts.manual_intro_start = 0
    opts.manual_intro_end = 0
    opts.manual_outro_start = 0
    opts.manual_outro_end = 0
    skip_btn.active = false
    skip_btn.kind = nil
    skip_btn.target = 0
    skip_btn.seg_len = 0
    skip_btn.hover = false
    mp.set_property("user-data/smart-skip/button", "")
    hide_click_binding()
    draw_skip_button()

    -- 优先级：本地精确 4 值（人工打点）> 飞牛服务端 2 值 > AniSkip/theintrodb 兜底。
    -- 两者并行发出，先到先写；本地命中后服务端/兜底不再覆盖对应区间（has_local_marks 守门）。
    load_local_marks(gen)
    load_server_config(gen)

    -- [lc-1265] 供 menu.lua 打点后立即刷新按钮（暂停时 time-pos 不变化，观察器不会触发）。
    -- 必须注册在 timepos_observed 提前返回之前：否则第 2 集起不会再注册，
    -- 打点后按钮不刷新（会带着旧落点去跳）。读的是当前 opts，无跨集风险。
    skip_shared.refresh = function()
        update_skip_button(mutils.timepos() or 0, detect_by_mode())
    end`,
        to: `    skip_state.intro_done = false
    skip_state.outro_done = false
    skip_shared.suppress_auto_until = 0
    -- 立即清空上一集的区间值：等待新数据期间不得用旧区间显示按钮（防跨集误跳）
    opts.manual_intro_start = 0
    opts.manual_intro_end = 0
    opts.manual_outro_start = 0
    opts.manual_outro_end = 0
    skip_btn.active = false
    skip_btn.kind = nil
    skip_btn.target = 0
    skip_btn.seg_len = 0
    skip_btn.hover = false
    mp.set_property("user-data/smart-skip/button", "")
    mp.set_property("user-data/smart-skip/last-auto-skip", "")
    hide_click_binding()
    draw_skip_button()

    -- 优先级：本地精确 4 值（人工打点）> 飞牛服务端 2 值 > AniSkip/theintrodb 兜底。
    -- 两者并行发出，先到先写；本地命中后服务端/兜底不再覆盖对应区间（has_local_marks 守门）。
    load_local_marks(gen)
    load_server_config(gen)

    -- [lc-1265] 供 menu.lua 打点/切开关后立即刷新状态（暂停时 time-pos 不变化，观察器不会触发）。
    -- 必须注册在 timepos_observed 提前返回之前：否则第 2 集起不会再注册，
    -- 打点后按钮不刷新（会带着旧落点去跳）。读的是当前 opts，无跨集风险。
    skip_shared.refresh = function()
        if not opts.enabled then
            if skip_btn.active then
                skip_btn.active = false
                skip_btn.kind = nil
                skip_btn.seg_len = 0
                skip_btn.hover = false
                mp.set_property("user-data/smart-skip/button", "")
                hide_click_binding()
                draw_skip_button()
            end
            return
        end
        update_skip_button(mutils.timepos() or 0, detect_by_mode())
    end`,
      },
    ],
    "smart_skip/main.lua"
  );
}

export function patchMenuText(text) {
  return replaceUnique(
    text,
    [
      {
        name: "uosc 根菜单新增「识别到直接自动跳过」开关与动态说明",
        from: `    -- 行为说明（「点击才跳过」是这个功能最容易被误解的点，保留一行常显说明）
    items[#items + 1] = {
        title      = '进入片头/片尾区间时屏幕出现按钮，点击后跳过',
        italic     = true,
        muted      = true,
        selectable = false,
        keep_open  = true,
    }

    items[#items + 1] = {
        title     = opts.enabled and '关闭跳过按钮' or '开启跳过按钮',
        hint      = opts.enabled and '当前已开启' or '当前已关闭',
        bold      = true,
        value     = { 'script-message-to', SCRIPT, 'menu:action', 'toggle', 'enabled' },
        keep_open = true,
    }`,
        to: `    -- [lc-2660] 动态行为说明 + 自动跳过开关
    items[#items + 1] = {
        title      = opts.auto_skip
            and '识别到片头/片尾后自动跳过（每集一次）'
            or '进入片头/片尾区间时出现按钮，点击跳过',
        italic     = true,
        muted      = true,
        selectable = false,
        keep_open  = true,
    }

    items[#items + 1] = {
        title     = opts.enabled and '关闭片头片尾跳过' or '开启片头片尾跳过',
        hint      = opts.enabled and '已开启' or '已关闭',
        bold      = true,
        active    = opts.enabled,
        value     = { 'script-message-to', SCRIPT, 'menu:action', 'toggle', 'enabled' },
        keep_open = true,
    }

    items[#items + 1] = {
        title     = '识别到直接自动跳过',
        hint      = opts.auto_skip and '已开启' or '已关闭',
        bold      = true,
        active    = opts.auto_skip,
        value     = { 'script-message-to', SCRIPT, 'menu:action', 'toggle', 'auto_skip' },
        keep_open = true,
    }`,
      },
      {
        name: "ModernGlass/透明悬浮 弹窗菜单新增「识别到直接自动跳过」开关",
        from: `    items[#items + 1] = g_info('进入片头/片尾区间时屏幕出现按钮，点击后跳过')
    items[#items + 1] = g_action(opts.enabled and '关闭跳过按钮' or '开启跳过按钮',
        opts.enabled and '当前已开启' or '当前已关闭', 'toggle', 'enabled', nil, opts.enabled)`,
        to: `    items[#items + 1] = g_info(opts.auto_skip
        and '识别到片头/片尾后自动跳过（每集一次）'
        or '进入片头/片尾区间时出现按钮，点击跳过')
    items[#items + 1] = g_action(opts.enabled and '关闭片头片尾跳过' or '开启片头片尾跳过',
        opts.enabled and '已开启' or '已关闭', 'toggle', 'enabled', nil, opts.enabled)
    items[#items + 1] = g_action('识别到直接自动跳过',
        opts.auto_skip and '已开启' or '已关闭', 'toggle', 'auto_skip', nil, opts.auto_skip)`,
      },
      {
        name: "menu:action 处理 toggle auto_skip（联动开启总开关）并刷新状态",
        from: `    if op == 'toggle' and id == 'enabled' then
        opts.enabled = not opts.enabled
        mutils.save_options()
        msg.info('跳过功能：' .. bool_sign(opts.enabled))
        return refresh_menu()
    end`,
        to: `    if op == 'toggle' and id == 'enabled' then
        opts.enabled = not opts.enabled
        mutils.save_options()
        msg.info('跳过功能：' .. bool_sign(opts.enabled))
        local shared = _G.fntv_skip_state
        if shared and shared.refresh then shared.refresh() end
        return refresh_menu()
    end

    if op == 'toggle' and id == 'auto_skip' then
        opts.auto_skip = not opts.auto_skip
        -- 防呆：若用户开启自动跳过时总开关是关的，顺手一并打开总开关，避免「开了却不生效」
        if opts.auto_skip and not opts.enabled then
            opts.enabled = true
        end
        mutils.save_options()
        msg.info('识别到直接自动跳过：' .. bool_sign(opts.auto_skip))
        local shared = _G.fntv_skip_state
        if shared and shared.refresh then shared.refresh() end
        return refresh_menu()
    end`,
      },
      {
        name: "seek_test 试跳校准时短暂抑制自动跳过",
        from: `    -- 试跳与回原位
    if op == 'seek_test' and id then`,
        to: `    -- 试跳与回原位（校准落点期间短暂抑制自动跳过，防止试跳到片尾起点立刻被跳走）
    if op == 'seek_test' and id then
        local shared = _G.fntv_skip_state
        if shared then shared.suppress_auto_until = mp.get_time() + 5 end`,
      },
    ],
    "smart_skip/menu.lua"
  );
}

function runOnDisk() {
  if (!fs.existsSync(SMART_SKIP_DIR)) {
    console.log(`[patch-smart-skip-auto] 目录不存在，跳过：${SMART_SKIP_DIR}`);
    return;
  }
  const tasks = [
    ["options.lua", patchOptionsText],
    ["main.lua", patchMainText],
    ["menu.lua", patchMenuText],
  ];
  let patched = 0;
  for (const [file, fn] of tasks) {
    const abs = path.join(SMART_SKIP_DIR, file);
    if (!fs.existsSync(abs)) {
      throw new Error(`目标不存在：${abs}`);
    }
    const orig = fs.readFileSync(abs, "utf8");
    const res = fn(orig);
    if (res.changed) {
      fs.writeFileSync(abs, res.text, "utf8");
      patched++;
      console.log(`[patch-smart-skip-auto] 已修复：${path.relative(root, abs)}（lc-2660）`);
    } else {
      console.log(`[patch-smart-skip-auto] ${file} 已含 lc-2660，跳过`);
    }
  }
  if (patched === 0) {
    console.log("[patch-smart-skip-auto] 全部文件均已含 lc-2660，跳过");
  }
}

const isMain =
  process.argv[1] &&
  path.resolve(process.argv[1]) === path.resolve(url.fileURLToPath(import.meta.url));

if (isMain) {
  try {
    runOnDisk();
  } catch (err) {
    console.error(`[patch-smart-skip-auto] ${err.message}`);
    process.exit(1);
  }
}
