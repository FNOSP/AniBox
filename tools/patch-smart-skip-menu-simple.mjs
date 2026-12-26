#!/usr/bin/env node
/**
 * [lc-3020] 构建期幂等补丁：
 *   1. 精简桌面端 smart_skip/menu.lua 的 glass_menu_props()（去掉冗长说明行、识别方式子菜单、
 *      显示窗口子菜单与快速跳过时长，只保留开/关、自动跳过、标记片头片尾、提前出现秒数、清除）；
 *   2. 将 smart_skip/mutils.lua 的 show_message() 从左下角 {\an1} 移至左上角 {\an7} 并优化文字样式。
 *
 * third_party/ 不入库，挂入 stage-bundle-resources.mjs 构建期自动应用。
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

const MARKER = "[lc-3020]";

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

export function patchMutilsShowMessage(text) {
  return replaceUnique(
    text,
    [
      {
        name: "show_message 移至左上角并优化文字样式",
        from: `function mutils.show_message(text, duration)
    duration = duration or 3 -- 默认显示3秒
    -- 设置OSD样式和对齐方式
    local ass = mp.get_property_osd("osd-ass-cc/0")
    -- {\\\\an1} 表示左下角对齐，{\\\\an2} 表示底部居中对齐
    local styled_text = ass .. "{\\\\an1}" .. text
    mp.osd_message(styled_text, duration)
end`,
        to: `function mutils.show_message(text, duration)
    duration = duration or 3 -- 默认显示3秒
    -- [lc-3020] 移至左上角 {\\an7}，优化字色、字号与描边对比度
    local ass = mp.get_property_osd("osd-ass-cc/0")
    local styled_text = ass .. "{\\\\an7\\\\b1\\\\fs24\\\\c&HF5F7FA&\\\\3c&H1A1412&\\\\bord2.6\\\\shad1}" .. text
    mp.osd_message(styled_text, duration)
end`,
      },
    ],
    "smart_skip/mutils.lua"
  );
}

export function patchMenuGlassSimple(text) {
  // [lc-3067] 本地新版 menu.lua 已在极简版基础上合入「显示跳过按钮」开关并改用 ±1 秒步进，
  // 且移除了 [lc-3020] 注释标记；直接幂等跳过，避免回退或靶串失配阻断打包。
  if (
    text.includes("g_action('显示跳过按钮'") &&
    text.includes("g_action('清除标记'") &&
    !text.includes("items = glass_detect_items()")
  ) {
    return { changed: false, text };
  }
  return replaceUnique(
    text,
    [
      {
        name: "精简 glass_menu_props 菜单",
        from: `    local items = {}
    items[#items + 1] = g_info(opts.auto_skip
        and '识别到片头/片尾后自动跳过（每集一次）'
        or '进入片头/片尾区间时出现按钮，点击跳过')
    items[#items + 1] = g_action(opts.enabled and '关闭片头片尾跳过' or '开启片头片尾跳过',
        opts.enabled and '已开启' or '已关闭', 'toggle', 'enabled', nil, opts.enabled)
    items[#items + 1] = g_action('识别到直接自动跳过',
        opts.auto_skip and '已开启' or '已关闭', 'toggle', 'auto_skip', nil, opts.auto_skip)
    items[#items + 1] = { title = '标记片头片尾', hint = marks_hint, items = glass_marks_items() }
    items[#items + 1] = { title = '识别方式', hint = mode_name(opts.detect_mode), items = glass_detect_items() }
    items[#items + 1] = { title = '按钮显示时机',
        hint = string.format('提前 %d 秒', mutils.lead_for(opts)), items = glass_timing_items() }
    items[#items + 1] = g_info(string.format('快速跳过时长：%d 秒', opts.manual_skip_duration or 0),
        '快捷键 Backspace')
    items[#items + 1] = g_step('− 10 秒', 'skipdur', -10)
    items[#items + 1] = g_step('+ 10 秒', 'skipdur', 10)`,
        to: `    -- [lc-3020] 极简版：仅保留开/关、自动跳过、标记、提前出现秒数与清除
    local items = {}
    items[#items + 1] = g_action('跳过片头片尾',
        opts.enabled and '已开' or '已关', 'toggle', 'enabled', nil, opts.enabled)
    items[#items + 1] = g_action('自动跳过',
        opts.auto_skip and '已开' or '已关', 'toggle', 'auto_skip', nil, opts.auto_skip)
    items[#items + 1] = { title = '标记片头片尾', hint = marks_hint, items = glass_marks_items() }
    items[#items + 1] = g_info(string.format('提前出现：%d 秒', mutils.lead_for(opts)))
    items[#items + 1] = g_step('− 5 秒', 'skip_lead', -5)
    items[#items + 1] = g_step('+ 5 秒', 'skip_lead', 5)
    items[#items + 1] = g_action('清除标记', nil, 'clean_skip_time', 'all')`,
      },
    ],
    "smart_skip/menu.lua"
  );
}

function applyFile(filename, fn) {
  const abs = path.join(SMART_SKIP_DIR, filename);
  if (!fs.existsSync(abs)) {
    console.log(`[patch-smart-skip-menu-simple] 文件不存在，跳过：${abs}`);
    return;
  }
  const orig = fs.readFileSync(abs, "utf8");
  const res = fn(orig);
  if (res.changed) {
    fs.writeFileSync(abs, res.text, "utf8");
    console.log(`[patch-smart-skip-menu-simple] 已修复：${path.relative(root, abs)}（lc-3020）`);
  } else {
    console.log(`[patch-smart-skip-menu-simple] ${filename} 已含 lc-3020，跳过`);
  }
}

function main() {
  applyFile("mutils.lua", patchMutilsShowMessage);
  applyFile("menu.lua", patchMenuGlassSimple);
}

if (process.argv[1] && path.resolve(process.argv[1]) === url.fileURLToPath(import.meta.url)) {
  try {
    main();
  } catch (err) {
    console.error(`[patch-smart-skip-menu-simple] ${err.message}`);
    process.exit(1);
  }
}
