#!/usr/bin/env node
/**
 * tools/patch-subtitle-controls.mjs
 *
 * 构建期幂等补丁：为桌面端 MPV 补齐底部控件栏字幕调节按钮、完整字幕调节菜单、
 * 清晰返回上一级导航与默认 ASS 智能缩放。
 *
 * 为什么必须做成入库补丁：
 *   `third_party/` 按仓库规则不入库，CI 每次从 R2 配置包解压覆盖；
 *   核心逻辑放在 `tools/mpv-scripts/anibox_subtitle.lua`（由 install-mpv-scripts.mjs 同步），
 *   上游皮肤与配置文件的接线由本脚本幂等注入并在 stage-bundle-resources.mjs 自动调用。
 *
 * 五处补丁（全部幂等、严格唯一靶串，兼容原版 / lc-3151 / lc-3152 增量升级）：
 *   1. modernz.lua（clear 透明皮肤 / glass 液态玻璃皮肤）：
 *      - 新增同源 Lucide SlidersHorizontal 24×24 图标 `anibox_sub_tune`；
 *      - 底部控件栏新增独立「字幕调节」按钮 `sub_settings`（紧邻 `sub_track`，悬停即弹完整字幕调节面板，
 *        点击打开、滚轮上下直接步进字号 50%~500%、右键一键重置 100%）；
 *      - 「字幕」弹窗精简聚焦（不冗余堆砌导致滚动裁切、去掉多余 `…` 省略号、右侧实时显示当前字号与清晰 `>` 箭头）；
 *      - 修复 `skin_open_json`：支持 `sep` 分组线、原地刷新重算文本转义与宽度、从「字幕」点进调节/次字幕自动压栈可返回上一级；
 *      - 优化 `menu_geometry` 与 `render_menu`：宽度上限放宽至 560px、字幕系菜单最多一屏显示 14 行、
 *        `clear` 皮肤下返回箭头/勾选/右箭头改深色实心并新增顶部「← 标题   返回」行与分隔线，支持子菜单内右键一键返回上一级；
 *      - 解除无内封字幕时 `sub_track` 在各布局与右键菜单中的禁用/隐藏限制；
 *      - 零新增 top-level local（避免触碰 LuaJIT 200 local 上限）。
 *   2. mpv.conf：
 *      - `sub-ass-override=no` → `sub-ass-override=scale`（配合 anibox_subtitle.lua 的每样式 Margin 缩放）。
 *   3. input.conf：
 *      - 右键字幕菜单增加「字幕样式与调节」与「次字幕（双语）」入口，快捷键接入 anibox_subtitle 持久化步进。
 *   4. uosc/lib/menus.lua：
 *      - uosc 皮肤下字幕列表头部补充「字幕样式与调节」直达项。
 *   5. script-opts/uosc.conf：
 *      - uosc 皮肤底部控件栏新增独立「字幕调节」按钮（`tune` 图标，紧邻字幕轨按钮）。
 */
import fs from "node:fs";
import path from "node:path";
import url from "node:url";

const root = path.resolve(path.dirname(url.fileURLToPath(import.meta.url)), "..");
const PC = path.join(root, "third_party", "fntv-mpv", "portable_config");

if (!fs.existsSync(PC)) {
  console.log(`[patch-subtitle-controls] ${PC} 不存在（配置包未就位），跳过`);
  process.exit(0);
}

function patchFile(relPath, marker, edits) {
  const target = path.join(PC, relPath);
  if (!fs.existsSync(target)) {
    console.error(`[patch-subtitle-controls] 目标不存在：${target}`);
    return false;
  }
  let text = fs.readFileSync(target, "utf8");
  if (text.includes(marker)) {
    console.log(`[patch-subtitle-controls] ${relPath} 已含 ${marker}，跳过`);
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
          console.error(`[patch-subtitle-controls] ${relPath} 靶串不唯一（${e.name}）`);
          return false;
        }
        matched = { idx, len: from.length };
        break;
      }
    }
    if (!matched) {
      if (e.optional && text.includes(fix(e.to))) continue;
      console.error(`[patch-subtitle-controls] ${relPath} 找不到靶串（${e.name}）`);
      return false;
    }
    text = text.slice(0, matched.idx) + fix(e.to) + text.slice(matched.idx + matched.len);
  }
  fs.writeFileSync(target, text, "utf8");
  console.log(`[patch-subtitle-controls] 已更新：${relPath}（${edits.length} 处，${marker}）`);
  return true;
}

let ok = true;

// ── 1. modernz.lua：底栏字幕调节按钮 + 返回上一级栈与深色图标 + 免省略宽度与行数 ──
ok = patchFile("scripts/modernz.lua", "lc-3155-sub-ux", [
  {
    name: "modernz 图标表新增同源 Lucide SlidersHorizontal（anibox_sub_tune）",
    skipIfPresent: `["anibox_sub_tune"]`,
    from: `    -- AniBox 自绘图标：层叠多版本（Material layers 风格，24x24 ASS drawing）
    ["anibox_version"] = "m 12 2.5 l 21 8.5 l 12 14.5 l 3 8.5 l 12 2.5 m 12 4.5 l 5.8 8.5 l 12 12.5 l 18.2 8.5 l 12 4.5 m 4.4 12.6 l 12 17.6 l 19.6 12.6 l 21 13.5 l 12 19.5 l 3 13.5 l 4.4 12.6 m 4.4 16.3 l 12 21.3 l 19.6 16.3 l 21 17.2 l 12 23.2 l 3 17.2 l 4.4 16.3",`,
    to: `    -- AniBox 自绘图标：层叠多版本（Material layers 风格，24x24 ASS drawing）
    ["anibox_version"] = "m 12 2.5 l 21 8.5 l 12 14.5 l 3 8.5 l 12 2.5 m 12 4.5 l 5.8 8.5 l 12 12.5 l 18.2 8.5 l 12 4.5 m 4.4 12.6 l 12 17.6 l 19.6 12.6 l 21 13.5 l 12 19.5 l 3 13.5 l 4.4 12.6 m 4.4 16.3 l 12 21.3 l 19.6 16.3 l 21 17.2 l 12 23.2 l 3 17.2 l 4.4 16.3",
    -- [lc-3152-sub-bar] 同源 Lucide SlidersHorizontal 图标（字幕调节底栏按钮，24x24 无交叠 ASS drawing）
    ["anibox_sub_tune"] = "m 2.5 3.6 l 10.2 3.6 10.2 5.4 2.5 5.4 m 13.1 2 l 14.9 2 14.9 7 13.1 7 m 14.9 3.6 l 21.5 3.6 21.5 5.4 14.9 5.4 m 2.5 11.1 l 7.1 11.1 7.1 12.9 2.5 12.9 m 7.1 9.5 l 8.9 9.5 8.9 14.5 7.1 14.5 m 11.8 11.1 l 21.5 11.1 21.5 12.9 11.8 12.9 m 2.5 18.6 l 12.2 18.6 12.2 20.4 2.5 20.4 m 15.1 17 l 16.9 17 16.9 22 15.1 22 m 16.9 18.6 l 21.5 18.6 21.5 20.4 16.9 20.4",`,
  },
  {
    name: "modernz icon_names 映射 sub_tune",
    skipIfPresent: `["fluent_sub_tune"]`,
    from: `    ["fluent_version"] = "anibox_version",
    ["fluent_version_filled"] = "anibox_version",`,
    to: `    ["fluent_version"] = "anibox_version",
    ["fluent_version_filled"] = "anibox_version",
    ["fluent_sub_tune"] = "anibox_sub_tune",
    ["fluent_sub_tune_filled"] = "anibox_sub_tune",`,
  },
  {
    name: "modernz build_icons 注册 sub_tune",
    skipIfPresent: `sub_tune        = o("sub_tune")`,
    from: `        -- 多版本切换按钮：层叠图标（24x24 自绘 drawing）
        version         = o("version"),`,
    to: `        -- 多版本切换按钮：层叠图标（24x24 自绘 drawing）
        version         = o("version"),
        -- 字幕调节按钮：Lucide SlidersHorizontal 同源滑块图标
        sub_tune        = o("sub_tune"),`,
  },
  {
    name: "modernz skin_convert_items 与 skin_open_json 支持分组线、返回压栈与原地刷新转义",
    from: `local function skin_convert_items(props, type_id)
    local out = {}
    for idx, it in ipairs(props.items or {}) do
        local row = { label = it.title or "", meta = it.hint, active = it.selected, keep_open = it.keep_open }
        if it.items and #it.items > 0 then
            local child = type_id .. "/" .. idx
            skin_json_menus[child] = { title = it.title, items = it.items }
            row.submenu = "json:" .. child
        elseif it.value and type(it.value) == "table" then
            local cmd, value = it.value, it.value
            row.action = function() mp.commandv(unpack(value)) end
        end
        out[#out + 1] = row
    end
    return out
end

local function skin_open_json(props, refresh)
    local type_id = tostring(props.type or "menu")
    skin_json_menus[type_id] = props
    local kind = "json:" .. type_id
    if refresh and menu then
        if menu.kind == kind then
            menu.items = skin_convert_items(props, type_id)
            menu.title = props.title
            menu.t0 = mp.get_time()
            request_tick()
            return
        end
        -- [lc-2023] 子菜单里操作后刷新：重建父行（顺带刷新子菜单缓存），
        -- 再把当前子菜单的行原地换掉，避免刷新后跳回根页
        local prefix = kind .. "/"
        if menu.kind:sub(1, #prefix) == prefix then
            skin_convert_items(props, type_id)
            local child = skin_json_menus[menu.kind:sub(6)]
            if child then
                menu.items = skin_convert_items(child, menu.kind:sub(6))
                menu.title = child.title
                menu.t0 = mp.get_time()
                request_tick()
                return
            end
        end
    end
    -- [lc-2036] update-menu-json 只负责刷新已打开的同类型弹窗；没开就不动作。
    -- 此前没开时落到 open_menu —— 弹幕每次匹配完成 uosc_danmaku 都会推
    -- update-menu-json（menu_bili_config），导致启动后不管碰哪个按钮都会
    -- 凭空弹出「弹幕配置」弹窗（用户日志 8.263s 实锤）。
    if refresh then return end
    -- [lc-2023] props.anchor：把弹窗钉在调用方指定的按钮上（smart_skip 传 "skip"）
    -- [lc-2024] 从行点击拉起的二级菜单（如弹幕的「B站弹幕配置」）：弹窗行点击会把
    -- 弹窗关掉，json 到达时 menu 已为 nil —— 若不给锚点就居中打开，且指针不在
    -- 弹窗矩形里，0.3s 后被悬停逻辑收起（「出现在中间一下就消失」）。
    -- 这里按优先级取锚点：调用方指定 > 当前打开弹窗的锚点 > 指针下的皮肤按钮。
    local anchor = props.anchor or (menu and menu.anchor) or skin_anchor.hovered()
    open_menu(kind, anchor, { arg = type_id, no_toggle = true })
    skin_anchor.lock(menu)
end`,
    to: `-- [lc-3155-sub-ux] JSON 菜单桥增强：支持 sep 分组线、原地刷新补全 ASS 转义与重算宽度、
-- 以及从「字幕」等已有弹窗点进子面板时自动压栈支持返回上一级
local function skin_convert_items(props, type_id)
    local out = {}
    for idx, it in ipairs(props.items or {}) do
        local row = {
            label = it.title or "",
            meta = it.hint,
            active = it.selected,
            keep_open = it.keep_open,
            sep = it.sep == true,
        }
        if it.items and #it.items > 0 then
            local child = type_id .. "/" .. idx
            skin_json_menus[child] = { title = it.title, items = it.items }
            row.submenu = "json:" .. child
        elseif it.value and type(it.value) == "table" then
            local value = it.value
            row.action = function() mp.commandv(unpack(value)) end
        end
        out[#out + 1] = row
    end
    return out
end

local function skin_open_json(props, refresh)
    local type_id = tostring(props.type or "menu")
    skin_json_menus[type_id] = props
    local kind = "json:" .. type_id
    local function esc_str(s)
        return mp.command_native({"escape-ass", tostring(s or "")})
    end
    local function prepare_rows(rows)
        for _, it in ipairs(rows) do
            it.raw = it.label
            it.label = esc_str(it.label)
            it.raw_meta = (it.meta and it.meta ~= "") and tostring(it.meta) or nil
            it.meta = (it.meta and it.meta ~= "") and esc_str(it.meta) or nil
        end
        return rows
    end
    if refresh and menu then
        if menu.kind == kind then
            menu.items = prepare_rows(skin_convert_items(props, type_id))
            menu.title = props.title and esc_str(props.title) or nil
            menu.geo = nil
            menu.longest = nil
            menu.t0 = mp.get_time()
            request_tick()
            return
        end
        -- [lc-2023] 子菜单里操作后刷新：重建父行（顺带刷新子菜单缓存），
        -- 再把当前子菜单的行原地换掉，避免刷新后跳回根页
        local prefix = kind .. "/"
        if menu.kind:sub(1, #prefix) == prefix then
            skin_convert_items(props, type_id)
            local child = skin_json_menus[menu.kind:sub(6)]
            if child then
                menu.items = prepare_rows(skin_convert_items(child, menu.kind:sub(6)))
                menu.title = child.title and esc_str(child.title) or nil
                menu.geo = nil
                menu.longest = nil
                menu.t0 = mp.get_time()
                request_tick()
                return
            end
        end
    end
    -- [lc-2036] update-menu-json 只负责刷新已打开的同类型弹窗；没开就不动作。
    if refresh then return end
    local anchor = props.anchor or (menu and menu.anchor) or skin_anchor.hovered()
    local open_opts = { arg = type_id, no_toggle = true }
    -- 从同锚点已有菜单（如「字幕」轨列表）点击进入时，自动压栈以显示返回上一级按钮
    if props.push_back and menu and menu.kind ~= kind then
        local stack = {}
        for i, v in ipairs(menu.stack or {}) do stack[i] = v end
        stack[#stack + 1] = { kind = menu.kind, arg = menu.arg, scroll = menu.scroll, row_y = menu.row_y }
        open_opts.stack = stack
        open_opts.back = true
        open_opts.at = menu.at
        open_opts.anchor_x = menu.anchor_x
        open_opts.anchor_y = menu.anchor_y
    end
    open_menu(kind, anchor, open_opts)
    skin_anchor.lock(menu)
end`,
  },
  {
    name: "modernz skin_menu_buttons 挂载 sub_settings 悬停即弹",
    skipIfPresent: `sub_settings = "msg:open-subtitle-menu"`,
    from: `local skin_menu_buttons = {
    danmaku = "danmaku",
    sub_track = "sub",`,
    to: `local skin_menu_buttons = {
    danmaku = "danmaku",
    sub_track = "sub",
    sub_settings = "msg:open-subtitle-menu",`,
  },
  {
    name: "modernz 字幕弹窗精简聚焦（去掉多余省略号与重复项，一屏展示并支持压栈返回）",
    from: [
      `        -- [lc-2024] 字幕功能行：加载文件（本地浏览器；代理播放自动委托 NAS 字幕菜单）、
        -- 在线搜索/下载（Assrt）、字幕延迟微调 —— 与弹幕弹窗同构
        if kind == "sub" then
            items[#items + 1] = {label = "加载字幕文件…", sep = true,
                action = function() mp.commandv("script-binding", "uosc/load-subtitles") end}
            items[#items + 1] = {label = "搜索/下载字幕",
                action = function() mp.commandv("script-message-to", "sub_assrt", "open-search-menu") end}
            items[#items + 1] = {label = "字幕延迟 +1 秒", keep_open = true,
                action = function() mp.commandv("no-osd", "add", "sub-delay", "1") end}
            items[#items + 1] = {label = "字幕延迟 -1 秒", keep_open = true,
                action = function() mp.commandv("no-osd", "add", "sub-delay", "-1") end}
            items[#items + 1] = {label = "字幕延迟清零", keep_open = true,
                action = function() mp.commandv("no-osd", "set", "sub-delay", "0") end}
        end`,
      `        -- [lc-3151-sub-controls] 字幕完整调节入口：样式调节面板（字号/位置/延迟/颜色/描边/底框/字体/ASS缩放）、
        -- 次字幕（双语）、外挂/在线加载与带实时 OSD 反馈的快捷时间偏移
        if kind == "sub" then
            items[#items + 1] = {label = "字幕调节与样式…", sep = true, keep_open = true,
                action = function() mp.commandv("script-message-to", "anibox_subtitle", "open-menu") end}
            items[#items + 1] = {label = "次字幕（双语）…", keep_open = true,
                action = function() mp.commandv("script-message-to", "anibox_subtitle", "open-secondary-menu") end}
            items[#items + 1] = {label = "加载字幕文件…", sep = true,
                action = function() mp.commandv("script-binding", "uosc/load-subtitles") end}
            items[#items + 1] = {label = "搜索/下载字幕",
                action = function() mp.commandv("script-message-to", "sub_assrt", "open-search-menu") end}
            items[#items + 1] = {label = "字幕延迟 +0.5 秒", keep_open = true,
                action = function() mp.commandv("script-message-to", "anibox_subtitle", "act", "step_delay", "0.5") end}
            items[#items + 1] = {label = "字幕延迟 -0.5 秒", keep_open = true,
                action = function() mp.commandv("script-message-to", "anibox_subtitle", "act", "step_delay", "-0.5") end}
            items[#items + 1] = {label = "字幕延迟清零", keep_open = true,
                action = function() mp.commandv("script-message-to", "anibox_subtitle", "act", "set_delay", "0") end}
        end`,
      `        -- [lc-3152-sub-bar] 字幕弹窗完整调节入口：快捷字号 ±10%（最高 500%）、样式调节面板、
        -- 次字幕（双语）、外挂/在线加载与带实时 OSD 反馈的快捷时间偏移
        if kind == "sub" then
            items[#items + 1] = {label = "字幕调节与样式…", sep = true, keep_open = true,
                action = function() mp.commandv("script-message-to", "anibox_subtitle", "open-menu", "sub_track") end}
            items[#items + 1] = {label = "次字幕（双语）…", keep_open = true,
                action = function() mp.commandv("script-message-to", "anibox_subtitle", "open-secondary-menu") end}
            items[#items + 1] = {label = "字号放大 +10%", sep = true, keep_open = true,
                action = function() mp.commandv("script-message-to", "anibox_subtitle", "act", "step_scale", "0.10") end}
            items[#items + 1] = {label = "字号缩小 -10%", keep_open = true,
                action = function() mp.commandv("script-message-to", "anibox_subtitle", "act", "step_scale", "-0.10") end}
            items[#items + 1] = {label = "加载字幕文件…", sep = true,
                action = function() mp.commandv("script-binding", "uosc/load-subtitles") end}
            items[#items + 1] = {label = "搜索/下载字幕",
                action = function() mp.commandv("script-message-to", "sub_assrt", "open-search-menu") end}
            items[#items + 1] = {label = "字幕延迟 +0.5 秒", keep_open = true,
                action = function() mp.commandv("script-message-to", "anibox_subtitle", "act", "step_delay", "0.5") end}
            items[#items + 1] = {label = "字幕延迟 -0.5 秒", keep_open = true,
                action = function() mp.commandv("script-message-to", "anibox_subtitle", "act", "step_delay", "-0.5") end}
            items[#items + 1] = {label = "字幕延迟清零", keep_open = true,
                action = function() mp.commandv("script-message-to", "anibox_subtitle", "act", "set_delay", "0") end}
        end`,
    ],
    to: `        -- [lc-3155-sub-ux] 字幕弹窗精简聚焦：无冗余省略号、一屏完整展示不裁切、
        -- 点击调节/次字幕自动压栈可返回上一级，右侧实时回显当前字号与清晰右箭头
        if kind == "sub" then
            local sub_pct = string.format("%d%%", math.floor((mp.get_property_number("sub-scale") or 1.0) * 100 + 0.5))
            local ssid = mp.get_property("secondary-sid")
            local sec_meta = (ssid and ssid ~= "no" and ssid ~= "") and ("轨 " .. ssid) or "关"
            items[#items + 1] = {label = "字幕样式与调节", meta = sub_pct, sep = true, keep_open = true, chevron = true,
                action = function() mp.commandv("script-message-to", "anibox_subtitle", "open-menu", "sub_track", "back") end}
            items[#items + 1] = {label = "次字幕（双语）", meta = sec_meta, keep_open = true, chevron = true,
                action = function() mp.commandv("script-message-to", "anibox_subtitle", "open-secondary-menu", "back") end}
            items[#items + 1] = {label = "加载外挂字幕", sep = true,
                action = function() mp.commandv("script-binding", "uosc/load-subtitles") end}
            items[#items + 1] = {label = "搜索/下载字幕",
                action = function() mp.commandv("script-message-to", "sub_assrt", "open-search-menu") end}
        end`,
  },
  {
    name: "modernz menu_geometry 放宽最大宽度、返回栏预留空间并计入 chevron",
    from: `    local widest = m.title and (estimate_text_width(m.title, st.title .. "{\\\\fs" .. MENU.title_fs .. "}") + (m.back and 24 or 0)) or 0
    if m.header then
        widest = widest + estimate_text_width(m.header.label, st.meta .. "{\\\\fs" .. MENU.meta_fs .. "}") + 40
    end
    -- a long list (a big folder) is sized by its longest entries only: measuring text
    -- waits on mpv, and hundreds of measurements would hold up opening the menu
    local sized = m.items
    if #sized > 16 then
        if not m.longest then
            local order = {}
            for i = 1, #sized do order[i] = sized[i] end
            table.sort(order, function(a, b) return #a.label + #(a.meta or "") > #b.label + #(b.meta or "") end)
            m.longest = {}
            for j = 1, math.min(12, #order) do m.longest[j] = order[j] end
        end
        sized = m.longest
    end
    for _, item in ipairs(sized) do
        local w = estimate_text_width(item.label, st.label .. fs_label)
            + (item.meta and (estimate_text_width(item.meta, st.meta .. fs_meta) + 20) or 0)
            + (item.submenu and 18 or 0) + (m.icons and not m.covers and item.active ~= nil and 22 or 0)
        if w > widest then widest = w end
    end
    local lead = m.covers and (COVER_X + COVER_W + COVER_GAP + 2) or m.icons and 40 or 32
    local w = math.floor(math.max(200, math.min(widest + lead + 2 * MENU.pad + 18, math.min(440, W - 24))))`,
    to: `    local widest = m.title and (estimate_text_width(m.title, st.title .. "{\\\\fs" .. MENU.title_fs .. "}") + (m.back and 76 or 0)) or 0
    if m.header then
        widest = widest + estimate_text_width(m.header.label, st.meta .. "{\\\\fs" .. MENU.meta_fs .. "}") + 40
    end
    -- a long list (a big folder) is sized by its longest entries only: measuring text
    -- waits on mpv, and hundreds of measurements would hold up opening the menu
    local sized = m.items
    if #sized > 16 then
        if not m.longest then
            local order = {}
            for i = 1, #sized do order[i] = sized[i] end
            table.sort(order, function(a, b) return #a.label + #(a.meta or "") > #b.label + #(b.meta or "") end)
            m.longest = {}
            for j = 1, math.min(12, #order) do m.longest[j] = order[j] end
        end
        sized = m.longest
    end
    for _, item in ipairs(sized) do
        local w = estimate_text_width(item.label, st.label .. fs_label)
            + (item.meta and (estimate_text_width(item.meta, st.meta .. fs_meta) + 22) or 0)
            + ((item.submenu or item.chevron) and 18 or 0) + (m.icons and not m.covers and item.active ~= nil and 22 or 0)
        if w > widest then widest = w end
    end
    local lead = m.covers and (COVER_X + COVER_W + COVER_GAP + 2) or m.icons and 40 or 32
    local w = math.floor(math.max(216, math.min(widest + lead + 2 * MENU.pad + 20, math.min(560, W - 24))))`,
  },
  {
    name: "modernz menu_geometry 字幕系菜单放宽一屏展示行数避免无故滚动裁切",
    from: `    -- the right-click menu shows all of its rows when they fit
    local most = (m.kind == "context" or m.kind == "detail") and #m.items or math.max(3, user_opts.menu_max_items)`,
    to: `    -- the right-click menu shows all of its rows when they fit; 字幕系菜单最多一屏展示 14 行避免无故淡出裁切
    local is_sub_menu = (m.kind == "sub") or (type(m.kind) == "string" and m.kind:sub(1, 20) == "json:anibox-subtitle")
    local most = (m.kind == "context" or m.kind == "detail") and #m.items
        or (is_sub_menu and math.max(14, user_opts.menu_max_items))
        or math.max(3, user_opts.menu_max_items)`,
  },
  {
    name: "modernz render_menu 修复 clear 皮肤返回箭头/勾选/右箭头配色并清晰展示返回栏",
    from: `    -- header: a section title, or a back row for submenus
    if menu.title then
        local cy = g.y + MENU.header_h / 2 + 2
        if menu.back then
            if menu.hover == 0 then highlight(g.y + MENU.pad, MENU.header_h - MENU.pad, menu.pressed == 0) end
            glyph("menu_back", inner_x + 13, cy, 14, 0x30)
            text(inner_x + 26, cy, 4, st.heading, MENU.fs, menu.title, 0)
        else
            if menu.header then
                -- a link on the right of the title row (another folder, ...)
                if menu.hover == 0 then highlight(g.y + MENU.pad, MENU.header_h - MENU.pad, menu.pressed == 0) end
                local muted = osc_color_convert(user_opts.muted_text_color)
                local lx = inner_x + inner_w - 10
                glyph("menu_chevron", lx - 4, cy, 12, menu.hover == 0 and 0 or 0x30, muted)
                text(lx - 16, cy, 6, st.meta, MENU.meta_fs, menu.header.label, menu.hover == 0 and 0 or 0x20)
            end
            text(g.x + 16, cy, 4, st.title, MENU.title_fs, menu.title, 0)
        end
    end

    local right = inner_x + inner_w - 10
    local wanted = {}
    -- [anibox] speed-slider 由下方专用轮盘分支绘制，通用行循环必须跳过（否则两套叠画）
    for r = 1, (menu.kind == "speed-slider" and 0 or g.rows) do
        local i = menu.scroll + r
        local item = menu.items[i]
        if not item then break end
        local ry = g.top + g.ys[r]
        -- [lc-2366] 折行的详情行：实际行高 = 标准行高 + 折出来的额外高度
        local extra_h = item.extra_h or 0
        local row_h = menu.row_h + extra_h
        local cy = ry + row_h / 2
        if item.sep and not g.scrolls then
            ass:new_event()
            ass:append(string.format("{\\\\rDefault\\\\an7\\\\bord0\\\\shad0\\\\blur0\\\\1c&HFFFFFF&\\\\1a&H%02X&%s}", mult_alpha(0xE2, cfade), cut_tag))
            ass:pos(XC(inner_x + 10), Y(ry - MENU.sep_h / 2 - 0.5))
            ass:draw_start()
            ass:rect_cw(0, 0, (inner_w - 20) * k, math.max(0.5, glass_edge_width()) * k)
            ass:draw_stop()
        end`,
    to: `    local glyph_c = MODERNZ_SKIN_CLEAR and "1C1410" or "FFFFFF"
    local sep_c = MODERNZ_SKIN_CLEAR and "1C1410" or "FFFFFF"
    local sep_a = MODERNZ_SKIN_CLEAR and 0xDC or 0xE2

    -- header: a section title, or a back row for submenus（返回上一级栏清晰可见，悬停整行高亮）
    if menu.title then
        local cy = g.y + MENU.header_h / 2 + 2
        if menu.back then
            if menu.hover == 0 then highlight(g.y + MENU.pad, MENU.header_h - MENU.pad, menu.pressed == 0) end
            glyph("menu_back", inner_x + 13, cy, 15, 0x00, glyph_c)
            text(inner_x + 28, cy, 4, st.heading, MENU.fs, menu.title, 0)
            text(inner_x + inner_w - 10, cy, 6, st.meta, MENU.meta_fs, "返回", menu.hover == 0 and 0 or 0x45)
            ass:new_event()
            ass:append(string.format("{\\\\rDefault\\\\an7\\\\bord0\\\\shad0\\\\blur0\\\\1c&H%s&\\\\1a&H%02X&%s}", sep_c, mult_alpha(sep_a, cfade), cut_tag))
            ass:pos(XC(inner_x + 10), Y(g.top - 1))
            ass:draw_start()
            ass:rect_cw(0, 0, (inner_w - 20) * k, math.max(0.5, glass_edge_width()) * k)
            ass:draw_stop()
        else
            if menu.header then
                -- a link on the right of the title row (another folder, ...)
                if menu.hover == 0 then highlight(g.y + MENU.pad, MENU.header_h - MENU.pad, menu.pressed == 0) end
                local muted = MODERNZ_SKIN_CLEAR and glyph_c or osc_color_convert(user_opts.muted_text_color)
                local lx = inner_x + inner_w - 10
                glyph("menu_chevron", lx - 4, cy, 12, menu.hover == 0 and 0 or 0x35, muted)
                text(lx - 16, cy, 6, st.meta, MENU.meta_fs, menu.header.label, menu.hover == 0 and 0 or 0x20)
            end
            text(g.x + 16, cy, 4, st.title, MENU.title_fs, menu.title, 0)
        end
    end

    local right = inner_x + inner_w - 10
    local wanted = {}
    -- [anibox] speed-slider 由下方专用轮盘分支绘制，通用行循环必须跳过（否则两套叠画）
    for r = 1, (menu.kind == "speed-slider" and 0 or g.rows) do
        local i = menu.scroll + r
        local item = menu.items[i]
        if not item then break end
        local ry = g.top + g.ys[r]
        -- [lc-2366] 折行的详情行：实际行高 = 标准行高 + 折出来的额外高度
        local extra_h = item.extra_h or 0
        local row_h = menu.row_h + extra_h
        local cy = ry + row_h / 2
        if item.sep and not g.scrolls then
            ass:new_event()
            ass:append(string.format("{\\\\rDefault\\\\an7\\\\bord0\\\\shad0\\\\blur0\\\\1c&H%s&\\\\1a&H%02X&%s}", sep_c, mult_alpha(sep_a, cfade), cut_tag))
            ass:pos(XC(inner_x + 10), Y(ry - MENU.sep_h / 2 - 0.5))
            ass:draw_start()
            ass:rect_cw(0, 0, (inner_w - 20) * k, math.max(0.5, glass_edge_width()) * k)
            ass:draw_stop()
        end`,
  },
  {
    name: "modernz render_menu 勾选图标与子菜单右箭头适配 clear 浅黑配色并支持 item.chevron",
    from: `        if menu.icons then
            if item.icon then glyph(item.icon, inner_x + (menu.covers and (COVER_X + COVER_W / 2) or 18), cy, MENU.icon, edge) end
            if item.active and not menu.covers then
                glyph("menu_check", right - 6, cy, MENU.glyph, edge)
                trail = right - 22
            end
        elseif item.active then
            glyph("menu_check", inner_x + 15, cy, MENU.glyph, edge)
        end
        if item.submenu then
            glyph("menu_chevron", right - 4, cy, 12, mult_alpha(0x50, edge), osc_color_convert(user_opts.muted_text_color))
            trail = right - 16
        end`,
    to: `        if menu.icons then
            if item.icon then glyph(item.icon, inner_x + (menu.covers and (COVER_X + COVER_W / 2) or 18), cy, MENU.icon, edge, glyph_c) end
            if item.active and not menu.covers then
                glyph("menu_check", right - 6, cy, MENU.glyph, edge, glyph_c)
                trail = right - 22
            end
        elseif item.active then
            glyph("menu_check", inner_x + 15, cy, MENU.glyph, edge, glyph_c)
        end
        if item.submenu or item.chevron then
            local chev_c = MODERNZ_SKIN_CLEAR and glyph_c or osc_color_convert(user_opts.muted_text_color)
            local chev_a = MODERNZ_SKIN_CLEAR and 0x45 or 0x50
            glyph("menu_chevron", right - 4, cy, 12, mult_alpha(chev_a, edge), chev_c)
            trail = right - 16
        end`,
  },
  {
    name: "modernz menu_event 子菜单内右键单击直接返回上一级",
    from: `        if source == "mbtn_left" or (source == "mbtn_right" and menu.at) then
            local row = menu_row_at(mx, my)
            -- 拖动过就别再当成单击（否则松手会跳到指针下那一档）
            if row and row == pressed and not (drag and drag.moved) then menu_activate(row) end
        end`,
    to: `        if source == "mbtn_right" and inside and not menu.at and menu.back then
            menu_activate(0)
        elseif source == "mbtn_left" or (source == "mbtn_right" and menu.at) then
            local row = menu_row_at(mx, my)
            -- 拖动过就别再当成单击（否则松手会跳到指针下那一档）
            if row and row == pressed and not (drag and drag.moved) then menu_activate(row) end
        end`,
  },
  {
    name: "modernz 底部控件栏（clear/glass）左侧新增独立「字幕调节」按钮",
    skipIfPresent: `{"sub_settings", btn, 78, icon, user_opts.subtitles_button, 0}`,
    from: `    local left = {
        {"danmaku", btn, 82, icon, true, 0},
        {"sub_track", btn, 80, icon, user_opts.subtitles_button, 0},`,
    to: `    local left = {
        {"danmaku", btn, 82, icon, true, 0},
        {"sub_track", btn, 80, icon, user_opts.subtitles_button, 0},
        {"sub_settings", btn, 78, icon, user_opts.subtitles_button, 0},`,
  },
  {
    name: "modernz bottombar 布局无内封字幕时也保留 sub_track",
    skipIfPresent: `if not state.is_image and user_opts.subtitles_button then left_side_button("sub_track", 750) end`,
    from: `    if playlist_button then left_side_button("playlist", 550) end
    if audio_track and user_opts.audio_tracks_button then left_side_button("audio_track", 650) end
    if subtitle_track and user_opts.subtitles_button then left_side_button("sub_track", 750) end`,
    to: `    if playlist_button then left_side_button("playlist", 550) end
    if audio_track and user_opts.audio_tracks_button then left_side_button("audio_track", 650) end
    if not state.is_image and user_opts.subtitles_button then left_side_button("sub_track", 750) end`,
  },
  {
    name: "modernz slim 布局无内封字幕时也保留 sub_track",
    skipIfPresent: `right_side_button("sub_track", 500, user_opts.subtitles_button and not state.is_image)`,
    from: `    right_side_button("sub_track", 500, user_opts.subtitles_button and state.sub_track_count > 0)`,
    to: `    right_side_button("sub_track", 500, user_opts.subtitles_button and not state.is_image)`,
  },
  {
    name: "modernz mini 布局无内封字幕时也保留 sub_track",
    skipIfPresent: `right_side_button("sub_track", 400, user_opts.subtitles_button and not state.is_image)`,
    from: `    right_side_button("sub_track", 400, user_opts.subtitles_button and state.sub_track_count > 0)`,
    to: `    right_side_button("sub_track", 400, user_opts.subtitles_button and not state.is_image)`,
  },
  {
    name: "modernz 新增 sub_settings 元素并解除 sub_track 无内封轨禁用",
    skipIfPresent: `new_element("sub_settings", "button")`,
    from: [
      `    --sub_track
    ne = new_element("sub_track", "button")
    ne.enabled = state.sub_track_count > 0
    ne.off = state.sub_track_count == 0 or not mp.get_property_native("sid")
    ne.content = icons.subtitle
    ne.tooltipF = function () return track_tooltip(locale.subtitle, "sub", "sid", state.sub_track_count) end
    ne.nothingavailable = locale.no_subs
    bind_buttons("sub_track")`,
      `    --sub_track（无内封字幕时仍允许点击以加载外挂字幕或调节字幕样式）
    ne = new_element("sub_track", "button")
    ne.enabled = not state.is_image
    ne.off = state.sub_track_count == 0 or not mp.get_property_native("sid")
    ne.content = icons.subtitle
    ne.tooltipF = function () return track_tooltip(locale.subtitle, "sub", "sid", state.sub_track_count) end
    ne.nothingavailable = locale.no_subs
    bind_buttons("sub_track")`,
    ],
    to: `    --sub_track（无内封字幕时仍允许点击以加载外挂字幕或调节字幕样式）
    ne = new_element("sub_track", "button")
    ne.enabled = not state.is_image
    ne.off = state.sub_track_count == 0 or not mp.get_property_native("sid")
    ne.content = icons.subtitle
    ne.tooltipF = function () return track_tooltip(locale.subtitle, "sub", "sid", state.sub_track_count) end
    ne.nothingavailable = locale.no_subs
    bind_buttons("sub_track")

    --sub_settings（底部控件栏独立字幕调节按钮：悬停即弹完整调节菜单，滚轮直调字号 50%~500%，右键恢复 100%）
    ne = new_element("sub_settings", "button")
    ne.enabled = not state.is_image
    ne.content = icons.sub_tune
    ne.tooltipF = function ()
        local pct = math.floor((mp.get_property_number("sub-scale") or 1.0) * 100 + 0.5)
        return "字幕调节（字号 " .. tostring(pct) .. "%）"
    end
    ne.eventresponder["mbtn_left_up"] = function ()
        mp.commandv("script-message-to", "anibox_subtitle", "open-menu", "sub_settings")
    end
    ne.eventresponder["mbtn_right_up"] = function ()
        mp.commandv("script-message-to", "anibox_subtitle", "act", "set_scale", "1.0")
    end
    ne.eventresponder["wheel_up_press"] = function ()
        mp.commandv("script-message-to", "anibox_subtitle", "act", "step_scale", "0.10")
    end
    ne.eventresponder["wheel_down_press"] = function ()
        mp.commandv("script-message-to", "anibox_subtitle", "act", "step_scale", "-0.10")
    end`,
  },
  {
    name: "modernz 右键菜单无内封字幕时也保留字幕入口",
    from: [
      `        if count.sub > 0 then
            add({icon = glyph_of(icons.subtitle), label = locale.subtitles, submenu = "sub",
                 meta = track_name(mp.get_property_native("current-tracks/sub"))})
        end`,
      `        if not state.is_image then
            add({icon = glyph_of(icons.subtitle), label = locale.subtitles, submenu = "sub",
                 meta = track_name(mp.get_property_native("current-tracks/sub"))})
        end`,
    ],
    to: `        if not state.is_image then
            add({icon = glyph_of(icons.subtitle), label = locale.subtitles, submenu = "sub",
                 meta = track_name(mp.get_property_native("current-tracks/sub"))})
        end`,
  },
]) && ok;

// ── 2. mpv.conf：默认 sub-ass-override=scale（保留特效 + 支持字号与 Margin 缩放）──
ok = patchFile("mpv.conf", "lc-3151-sub-scale", [
  {
    name: "mpv.conf sub-ass-override 改为 scale",
    from: `sub-ass-override=no
# 内封字体：片源自带的 .ttf/.otf（mkv 附件）要加载，否则字幕组指定字体缺失会回退`,
    to: `# [lc-3151-sub-scale] scale 模式：100% 倍率与 no 完全一致，放大时联动 anibox_subtitle.lua 同步缩放每样式 Margin 防双语叠字
sub-ass-override=scale
# 内封字体：片源自带的 .ttf/.otf（mkv 附件）要加载，否则字幕组指定字体缺失会回退`,
  },
]) && ok;

// ── 3. input.conf：右键字幕菜单补全调节面板入口与步进持久化接线 ──────────
ok = patchFile("input.conf", "lc-3151-sub-menu", [
  {
    name: "input.conf 字幕右键菜单补全调节入口",
    from: `#_         cycle sub                                                                     #menu: 字幕 > 切换 主字幕
_          cycle sub-ass-override;show-text 主字幕样式:\${sub-ass-override}                 #menu: 字幕 > 切换 主字幕渲染样式
_          cycle-values sub-ass-override force yes;show-text 字幕样式:\${sub-ass-override==force and "强制用户样式" or "恢复"}  #menu: 字幕 > 强制用户样式 开/关
_          cycle sub-use-margins                                                          #menu: 字幕 > 切换 主字幕底部位置 > 开/关 srt字幕输出到黑边
_          cycle sub-ass-force-margins                                                    #menu: 字幕 > 切换 主字幕底部位置 > 开/关 ass字幕输出到黑边
_          cycle stretch-image-subs-to-screen                                             #menu: 字幕 > 切换 主字幕底部位置 > 开/关 pgs字幕输出到黑边
_          ignore                                                                         #menu: 字幕 > -
e          cycle secondary-sid                                                            #menu: 字幕 > 切换 次字幕
CTRL+e     cycle secondary-sub-ass-override;show-text 主字幕样式:\${secondary-sub-ass-override} #menu: 字幕 > 切换 次字幕渲染样式
_          ignore                                                                         #menu: 字幕 > -
z          add sub-delay -0.1                                                             #menu: 字幕 > 延迟 -0.1
x          add sub-delay  0.1                                                             #menu: 字幕 > 延迟 +0.1
CTRL+z     add sub-pos -1                                                                 #menu: 字幕 > 上移
CTRL+x     add sub-pos +1                                                                 #menu: 字幕 > 下移
Z          add sub-scale -0.1                                                             #menu: 字幕 > 字号 -0.1
X          add sub-scale  0.1                                                             #menu: 字幕 > 字号 +0.1
_          ignore                                                                         #menu: 字幕 > -
_          set sub-delay 0; set sub-pos 100; set sub-scale 1.0                            #menu: 字幕 > 恢复初始`,
    to: `# [lc-3151-sub-menu] 补全桌面端字幕调节面板入口、精确步进与持久化接线
_          script-message-to anibox_subtitle open-menu                                    #menu: 字幕 > 字幕样式与调节
_          script-message-to anibox_subtitle open-secondary-menu                          #menu: 字幕 > 次字幕（双语）
_          ignore                                                                         #menu: 字幕 > -
#_         cycle sub                                                                     #menu: 字幕 > 切换 主字幕
_          script-message-to anibox_subtitle act cycle_ass_mode                           #menu: 字幕 > 切换 ASS 渲染模式
_          script-message-to anibox_subtitle act toggle force_override                    #menu: 字幕 > 强制自定义样式 开/关
_          script-message-to anibox_subtitle act toggle useMargins                        #menu: 字幕 > 切换 主字幕底部位置 > 开/关 SRT 字幕输出到黑边
_          script-message-to anibox_subtitle act toggle assForceMargins                   #menu: 字幕 > 切换 主字幕底部位置 > 开/关 ASS 字幕输出到黑边
_          script-message-to anibox_subtitle act toggle stretchImageSubs                  #menu: 字幕 > 切换 主字幕底部位置 > 开/关 PGS 字幕输出到黑边
_          ignore                                                                         #menu: 字幕 > -
e          cycle secondary-sid                                                            #menu: 字幕 > 切换 次字幕
CTRL+e     cycle secondary-sub-ass-override;show-text 次字幕样式:\${secondary-sub-ass-override} #menu: 字幕 > 切换 次字幕渲染样式
_          ignore                                                                         #menu: 字幕 > -
z          script-message-to anibox_subtitle act step_delay -0.1                          #menu: 字幕 > 延迟 -0.1 秒
x          script-message-to anibox_subtitle act step_delay  0.1                          #menu: 字幕 > 延迟 +0.1 秒
CTRL+z     script-message-to anibox_subtitle act step_pos -2                              #menu: 字幕 > 上移
CTRL+x     script-message-to anibox_subtitle act step_pos  2                              #menu: 字幕 > 下移
Z          script-message-to anibox_subtitle act step_scale -0.1                          #menu: 字幕 > 字号 -10%
X          script-message-to anibox_subtitle act step_scale  0.1                          #menu: 字幕 > 字号 +10%
_          ignore                                                                         #menu: 字幕 > -
_          script-message-to anibox_subtitle act reset_all                                #menu: 字幕 > 恢复默认字幕设置`,
  },
]) && ok;

// ── 1b. modernz.lua：当 anibox_subtitle 已声明接管主/次字幕位置时，停止单方面抢写 sub-pos ──
// 注意：mpv 中 user-data/* 节点用 mp.get_property() 返回 JSON 编码串（带双引号 "\"yes\""），
// 必须使用 mp.get_property_native("user-data/anibox/sub-pos-managed") 才能拿到原生字符串 "yes"！
ok = patchFile("scripts/modernz.lua", "lc-3161-subpos-yield-native", [
  {
    name: "modernz update_margins/reset_margins 使用 get_property_native 正确让出 sub-pos 给 anibox_subtitle",
    from: [
      `-- [lc-3159-subpos-yield] 当 anibox_subtitle 接管主/次字幕协调定位时，modernz 只发布 user-data/osc/margins，
-- 不再单独抢写 sub-pos，彻底消除底栏显隐瞬间双脚本打架导致的字幕跳动与双语叠字
local function reset_margins()
    -- restore subtitle position if it was changed
    if state.osc_adjusted_subpos ~= nil then
        if mp.get_property("user-data/anibox/sub-pos-managed") ~= "yes" then
            mp.set_property_number("sub-pos", state.user_subpos)
        end
        state.osc_adjusted_subpos = nil
    end
    set_margin_offset("osd-margin-y", 0)
end

local function update_margins()
    local use_margins = get_hidetimeout() < 0 or user_opts.dynamic_margins
    local top_vis = state.wc_visible
    local bottom_vis = state.osc_visible
    local margins = {
        l = 0,
        r = 0,
        t = (use_margins and top_vis) and osc_param.video_margins.t or 0,
        b = (use_margins and bottom_vis) and osc_param.video_margins.b or 0,
    }

    -- raise amount is based on OSC height
    if user_opts.sub_margins and mp.get_property_native("sid")
        and mp.get_property("user-data/anibox/sub-pos-managed") ~= "yes" then`,
      `local function reset_margins()
    -- restore subtitle position if it was changed
    if state.osc_adjusted_subpos ~= nil then
        mp.set_property_number("sub-pos", state.user_subpos)
        state.osc_adjusted_subpos = nil
    end
    set_margin_offset("osd-margin-y", 0)
end

local function update_margins()
    local use_margins = get_hidetimeout() < 0 or user_opts.dynamic_margins
    local top_vis = state.wc_visible
    local bottom_vis = state.osc_visible
    local margins = {
        l = 0,
        r = 0,
        t = (use_margins and top_vis) and osc_param.video_margins.t or 0,
        b = (use_margins and bottom_vis) and osc_param.video_margins.b or 0,
    }

    -- raise amount is based on OSC height
    if user_opts.sub_margins and mp.get_property_native("sid") then`,
    ],
    to: `-- [lc-3161-subpos-yield-native] 当 anibox_subtitle 接管主/次字幕协调定位时，modernz 只发布 user-data/osc/margins，
-- 不再单独抢写 sub-pos（必须用 get_property_native 读取 user-data 节点，get_property 会带 JSON 引号导致判定失效）
local function reset_margins()
    -- restore subtitle position if it was changed
    if state.osc_adjusted_subpos ~= nil then
        if mp.get_property_native("user-data/anibox/sub-pos-managed") ~= "yes" then
            mp.set_property_number("sub-pos", state.user_subpos)
        end
        state.osc_adjusted_subpos = nil
    end
    set_margin_offset("osd-margin-y", 0)
end

local function update_margins()
    local use_margins = get_hidetimeout() < 0 or user_opts.dynamic_margins
    local top_vis = state.wc_visible
    local bottom_vis = state.osc_visible
    local margins = {
        l = 0,
        r = 0,
        t = (use_margins and top_vis) and osc_param.video_margins.t or 0,
        b = (use_margins and bottom_vis) and osc_param.video_margins.b or 0,
    }

    -- raise amount is based on OSC height
    if user_opts.sub_margins and mp.get_property_native("sid")
        and mp.get_property_native("user-data/anibox/sub-pos-managed") ~= "yes" then`,
  },
]) && ok;

// ── 4. uosc/lib/menus.lua：uosc 皮肤下字幕列表直达「字幕样式与调节」 ─────
ok = patchFile("scripts/uosc/lib/menus.lua", "lc-3151-uosc-sub", [
  {
    name: "uosc 字幕轨菜单增加字幕调节入口",
    from: `		if opts.load_command then
			items[#items + 1] = {
				title = t('Load'),
				bold = true,
				italic = false,
				hint = t('open file'),
				value = '{load}',
				actions = opts.download_command
					and {{name = 'download', icon = 'language', label = t('Search online')}}
					or nil,
			}
		end`,
    to: `		if opts.load_command then
			items[#items + 1] = {
				title = t('Load'),
				bold = true,
				italic = false,
				hint = t('open file'),
				value = '{load}',
				actions = opts.download_command
					and {{name = 'download', icon = 'language', label = t('Search online')}}
					or nil,
			}
		end
		-- [lc-3151-uosc-sub] uosc 皮肤下字幕列表直达全功能字幕调节面板
		if opts.type == 'sub' then
			items[#items + 1] = {
				title = '字幕样式与调节',
				hint = '字号 / 位置 / 延迟 / 颜色 / 描边 / 底框',
				value = '{anibox_sub_controls}',
			}
		end`,
  },
  {
    name: "uosc 字幕轨菜单响应字幕调节入口点击",
    from: `	local function handle_activate(event)
		if event.value == '{load}' then
			mp.command(event.action == 'download' and opts.download_command or opts.load_command)`,
    to: `	local function handle_activate(event)
		if event.value == '{anibox_sub_controls}' then
			mp.commandv('script-message-to', 'anibox_subtitle', 'open-menu')
		elseif event.value == '{load}' then
			mp.command(event.action == 'download' and opts.download_command or opts.load_command)`,
  },
]) && ok;

// ── 5. script-opts/uosc.conf：uosc 皮肤底部控件栏新增独立「字幕调节」按钮 ──
ok = patchFile("script-opts/uosc.conf", "lc-3152-uosc-sub-btn", [
  {
    name: "uosc 底栏 controls 新增字幕调节按钮",
    from: `controls=open-file,<video,audio>gap:0.24,<video,audio>audio,<video,audio>gap:0.24,<video,audio>subtitles,`,
    to: `# [lc-3152-uosc-sub-btn] uosc 底栏紧邻字幕按钮新增独立字幕调节入口
controls=open-file,<video,audio>gap:0.24,<video,audio>audio,<video,audio>gap:0.24,<video,audio>subtitles,<video,audio>gap:0.24,<video,audio>command:tune:script-message-to anibox_subtitle open-menu?字幕调节,`,
  },
]) && ok;

process.exit(ok ? 0 : 1);
