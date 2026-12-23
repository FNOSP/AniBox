#!/usr/bin/env node
/**
 * [lc-3019] 构建期幂等补丁：修复桌面端 mpv smart_skip/ask.lua 跳过提示在左下角且样式简陋的问题。
 *
 * 根因：
 *   上游 ask.lua 注释写的是「左上角 {\an7}」，但 draw() 实际写成了 `{\an1\bord2\shad0\fs28}`（左下角），
 *   且字号过大、无层次对比、贴边显示。
 *
 * 修复：
 *   1. 位置改为左上角 `{\an7\pos(x,y)}`（按 osd 分辨率留出安全边距，避开左上角标题栏）；
 *   2. 主文案改为高对比白色半粗体，按键提示改为柔和浅灰次级字色与小字号，增强描边与微阴影；
 *   3. 去掉 hint_text 中的中点 `·` 分隔符。
 *
 * third_party/ 不入库，挂入 stage-bundle-resources.mjs 构建期自动应用。
 */
import fs from "node:fs";
import path from "node:path";
import url from "node:url";

const root = path.resolve(path.dirname(url.fileURLToPath(import.meta.url)), "..");
const ASK_LUA = path.join(
  root,
  "third_party",
  "fntv-mpv",
  "portable_config",
  "scripts",
  "smart_skip",
  "ask.lua"
);

const MARKER = "[lc-3019]";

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

export function patchAskText(text) {
  return replaceUnique(
    text,
    [
      {
        name: "hint_text 去掉中点分隔符",
        from: `        return string.format("(y/n · %ds 后默认：%s)", t, def)`,
        to: `        return string.format("y/n  %ds 后默认：%s", t, def)`,
      },
      {
        name: "draw 移至左上角并优化 ASS 文字样式",
        from: `local function draw(message, hint)
    if not state.ov then state.ov = mp.create_osd_overlay("ass-events") end
    local w, h = mp.get_osd_size()
    state.ov.res_x, state.ov.res_y = w or 1920, h or 1080
    -- 左上角 {\\an7}，加描边提可读性
    state.ov.data = string.format("{\\\\an1\\\\bord2\\\\shad0\\\\fs28}%s {\\\\fs22}%s",
        message, hint or "(y/n)")
    state.ov:update()
end`,
        to: `local function draw(message, hint)
    if not state.ov then state.ov = mp.create_osd_overlay("ass-events") end
    local w, h = mp.get_osd_size()
    local rw, rh = w or 1920, h or 1080
    state.ov.res_x, state.ov.res_y = rw, rh
    -- [lc-3019] 移至左上角 {\\an7\\pos(x,y)}，避开顶部标题栏并优化层次与对比度
    local pad_x = math.max(20, math.floor(rw * 0.018))
    local pad_y = math.max(48, math.floor(rh * 0.058))
    local main_fs = math.max(20, math.floor(rh * 0.022))
    local sub_fs = math.max(16, math.floor(rh * 0.017))
    state.ov.data = string.format(
        "{\\\\an7\\\\pos(%d,%d)\\\\b1\\\\fs%d\\\\c&HF5F7FA&\\\\3c&H1A1412&\\\\4c&H000000&\\\\bord2.6\\\\shad1.2}%s {\\\\b0\\\\fs%d\\\\c&HD0D7E2&\\\\bord2\\\\shad1}%s",
        pad_x, pad_y, main_fs, message, sub_fs, hint or "y/n")
    state.ov:update()
end`,
      },
    ],
    "smart_skip/ask.lua"
  );
}

function main() {
  if (!fs.existsSync(ASK_LUA)) {
    console.log(`[patch-smart-skip-ask-style] 文件不存在，跳过：${ASK_LUA}`);
    return;
  }
  const orig = fs.readFileSync(ASK_LUA, "utf8");
  const res = patchAskText(orig);
  if (res.changed) {
    fs.writeFileSync(ASK_LUA, res.text, "utf8");
    console.log(`[patch-smart-skip-ask-style] 已修复：${path.relative(root, ASK_LUA)}（lc-3019）`);
  } else {
    console.log(`[patch-smart-skip-ask-style] ask.lua 已含 lc-3019，跳过`);
  }
}

if (process.argv[1] && path.resolve(process.argv[1]) === url.fileURLToPath(import.meta.url)) {
  try {
    main();
  } catch (err) {
    console.error(`[patch-smart-skip-ask-style] ${err.message}`);
    process.exit(1);
  }
}
