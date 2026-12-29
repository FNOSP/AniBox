#!/usr/bin/env node
/**
 * tools/patch-subtitle-controls.mjs
 *
 * 构建期幂等补丁：为桌面端 MPV 补齐底部控件栏字幕调节按钮、完整字幕调节菜单与默认 ASS 智能缩放。
 *
 * 为什么必须做成入库补丁：
 *   `third_party/` 按仓库规则不入库，CI 每次从 R2 配置包解压覆盖；
 *   核心逻辑放在 `tools/mpv-scripts/anibox_subtitle.lua`（由 install-mpv-scripts.mjs 同步），
 *   上游皮肤与配置文件的接线由本脚本幂等注入并在 stage-bundle-resources.mjs 自动调用。
 *
 * 五处补丁（全部幂等、严格唯一靶串，并兼容从原版或 lc-3151 增量升级）：
 *   1. modernz.lua（clear 透明皮肤 / glass 液态玻璃皮肤）：
 *      - 新增同源 Lucide SlidersHorizontal 24×24 图标 `anibox_sub_tune`；
 *      - 底部控件栏新增独立「字幕调节」按钮 `sub_settings`（紧邻 `sub_track`，悬停即弹完整字幕调节面板，
 *        点击打开、滚轮上下直接步进字号 50%~500%、右键一键重置 100%）；
 *      - 字幕弹窗本身新增字号放大/缩小、字幕调节与样式、次字幕（双语）及 ±0.5s 延迟微调；
 *      - 解除无内封字幕时 `sub_track` 在各布局与右键菜单中的禁用/隐藏限制；
 *      - 零新增 top-level local（避免触碰 LuaJIT 200 local 上限）。
 *   2. mpv.conf：
 *      - `sub-ass-override=no` → `sub-ass-override=scale`（配合 anibox_subtitle.lua 的每样式 Margin 缩放）。
 *   3. input.conf：
 *      - 右键字幕菜单增加「字幕调节与样式…」与「次字幕（双语）…」入口；
 *      - 快捷键接入 anibox_subtitle 步进并落盘（支持 50%~500% 字号与位置防污染）。
 *   4. uosc/lib/menus.lua：
 *      - uosc 皮肤下字幕列表头部补充「字幕调节与样式…」直达项。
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

// ── 1. modernz.lua：底部控件栏新增独立「字幕调节」按钮 + 增强字幕弹窗 + 无内封轨可用 ──
ok = patchFile("scripts/modernz.lua", "lc-3152-sub-bar", [
  {
    name: "modernz 图标表新增同源 Lucide SlidersHorizontal（anibox_sub_tune）",
    from: `    -- AniBox 自绘图标：层叠多版本（Material layers 风格，24x24 ASS drawing）
    ["anibox_version"] = "m 12 2.5 l 21 8.5 l 12 14.5 l 3 8.5 l 12 2.5 m 12 4.5 l 5.8 8.5 l 12 12.5 l 18.2 8.5 l 12 4.5 m 4.4 12.6 l 12 17.6 l 19.6 12.6 l 21 13.5 l 12 19.5 l 3 13.5 l 4.4 12.6 m 4.4 16.3 l 12 21.3 l 19.6 16.3 l 21 17.2 l 12 23.2 l 3 17.2 l 4.4 16.3",`,
    to: `    -- AniBox 自绘图标：层叠多版本（Material layers 风格，24x24 ASS drawing）
    ["anibox_version"] = "m 12 2.5 l 21 8.5 l 12 14.5 l 3 8.5 l 12 2.5 m 12 4.5 l 5.8 8.5 l 12 12.5 l 18.2 8.5 l 12 4.5 m 4.4 12.6 l 12 17.6 l 19.6 12.6 l 21 13.5 l 12 19.5 l 3 13.5 l 4.4 12.6 m 4.4 16.3 l 12 21.3 l 19.6 16.3 l 21 17.2 l 12 23.2 l 3 17.2 l 4.4 16.3",
    -- [lc-3152-sub-bar] 同源 Lucide SlidersHorizontal 图标（字幕调节底栏按钮，24x24 无交叠 ASS drawing）
    ["anibox_sub_tune"] = "m 2.5 3.6 l 10.2 3.6 10.2 5.4 2.5 5.4 m 13.1 2 l 14.9 2 14.9 7 13.1 7 m 14.9 3.6 l 21.5 3.6 21.5 5.4 14.9 5.4 m 2.5 11.1 l 7.1 11.1 7.1 12.9 2.5 12.9 m 7.1 9.5 l 8.9 9.5 8.9 14.5 7.1 14.5 m 11.8 11.1 l 21.5 11.1 21.5 12.9 11.8 12.9 m 2.5 18.6 l 12.2 18.6 12.2 20.4 2.5 20.4 m 15.1 17 l 16.9 17 16.9 22 15.1 22 m 16.9 18.6 l 21.5 18.6 21.5 20.4 16.9 20.4",`,
  },
  {
    name: "modernz icon_names 映射 sub_tune",
    from: `    ["fluent_version"] = "anibox_version",
    ["fluent_version_filled"] = "anibox_version",`,
    to: `    ["fluent_version"] = "anibox_version",
    ["fluent_version_filled"] = "anibox_version",
    ["fluent_sub_tune"] = "anibox_sub_tune",
    ["fluent_sub_tune_filled"] = "anibox_sub_tune",`,
  },
  {
    name: "modernz build_icons 注册 sub_tune",
    from: `        -- 多版本切换按钮：层叠图标（24x24 自绘 drawing）
        version         = o("version"),`,
    to: `        -- 多版本切换按钮：层叠图标（24x24 自绘 drawing）
        version         = o("version"),
        -- 字幕调节按钮：Lucide SlidersHorizontal 同源滑块图标
        sub_tune        = o("sub_tune"),`,
  },
  {
    name: "modernz skin_menu_buttons 挂载 sub_settings 悬停即弹",
    from: `local skin_menu_buttons = {
    danmaku = "danmaku",
    sub_track = "sub",`,
    to: `local skin_menu_buttons = {
    danmaku = "danmaku",
    sub_track = "sub",
    sub_settings = "msg:open-subtitle-menu",`,
  },
  {
    name: "modernz 字幕弹窗功能行扩展（字号 ±10%、完整调节面板、次字幕与 ±0.5s 延迟）",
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
    ],
    to: `        -- [lc-3152-sub-bar] 字幕弹窗完整调节入口：快捷字号 ±10%（最高 500%）、样式调节面板、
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
  },
  {
    name: "modernz 底部控件栏（clear/glass）左侧新增独立「字幕调节」按钮",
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
    from: `    if playlist_button then left_side_button("playlist", 550) end
    if audio_track and user_opts.audio_tracks_button then left_side_button("audio_track", 650) end
    if subtitle_track and user_opts.subtitles_button then left_side_button("sub_track", 750) end`,
    to: `    if playlist_button then left_side_button("playlist", 550) end
    if audio_track and user_opts.audio_tracks_button then left_side_button("audio_track", 650) end
    if not state.is_image and user_opts.subtitles_button then left_side_button("sub_track", 750) end`,
  },
  {
    name: "modernz slim 布局无内封字幕时也保留 sub_track",
    from: `    right_side_button("sub_track", 500, user_opts.subtitles_button and state.sub_track_count > 0)`,
    to: `    right_side_button("sub_track", 500, user_opts.subtitles_button and not state.is_image)`,
  },
  {
    name: "modernz mini 布局无内封字幕时也保留 sub_track",
    from: `    right_side_button("sub_track", 400, user_opts.subtitles_button and state.sub_track_count > 0)`,
    to: `    right_side_button("sub_track", 400, user_opts.subtitles_button and not state.is_image)`,
  },
  {
    name: "modernz 新增 sub_settings 元素并解除 sub_track 无内封轨禁用",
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
_          script-message-to anibox_subtitle open-menu                                    #menu: 字幕 > 字幕调节与样式…
_          script-message-to anibox_subtitle open-secondary-menu                          #menu: 字幕 > 次字幕（双语）…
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

// ── 4. uosc/lib/menus.lua：uosc 皮肤下字幕列表直达「字幕调节与样式…」 ─────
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
				title = '字幕调节与样式…',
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
