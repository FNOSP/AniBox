#!/usr/bin/env node
/**
 * [lc-2767] 构建期补丁：修复 smart_skip 起播前收到 skip-metadata 时因 path=nil 崩溃退出，
 * 导致底栏「跳过片头片尾」按钮点击/悬停无弹窗且跳过功能整体失效的问题。
 *
 * 根因：
 *   Rust 侧起播时会立即通过 IPC 发送 `script-message skip-metadata`（含空表 `{}` 清残留）。
 *   若该消息早于 mpv 完成 `loadfile` 设置 `path` 属性到达，`smart_skip/main.lua` 会立即调用
 *   `try_aniskip_fallback()`，并将 `nil` 传给 `mutils.extract_id_and_query(url)`。
 *   `extract_id_and_query` 未判空直接调用 `url:match(...)` 抛出未捕获 Lua 异常，
 *   mpv 随即销毁整个 `smart_skip` 脚本实例，后续 `open-skip-menu` 无人响应。
 *
 * 改动两个上游脚本（位于 third_party/fntv-mpv/portable_config/scripts/smart_skip/）：
 *   1. mutils.lua：`extract_id_and_query(url)` 入口校验 `type(url) == "string" and url ~= ""`，
 *      兜住 main.lua / api.lua 全部调用点。
 *   2. main.lua：`skip-metadata` 回调在空表（n == 0）或当前 `path` 为空时不触发兜底查询
 *      （非空元数据已存入 skip_meta_map，待 file-loaded 后由 load_server_config 正常命中）。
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

const MARKER = "[lc-2767]";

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

export function patchMutilsText(text) {
  return replaceUnique(
    text,
    [
      {
        name: "extract_id_and_query 入口判空",
        from: `function mutils.extract_id_and_query(url)
    -- 提取 id （playvideo/后到 ? 前）
    local id = url:match("/playvideo/([^%?]+)")`,
        to: `function mutils.extract_id_and_query(url)
    -- [lc-2767] 起播前或空闲态 mp.get_property("path") 可能为 nil，先判空防止脚本崩溃退出
    if type(url) ~= "string" or url == "" then
        return nil, nil
    end
    -- 提取 id （playvideo/后到 ? 前）
    local id = url:match("/playvideo/([^%?]+)")`,
      },
    ],
    "smart_skip/mutils.lua"
  );
}

export function patchMainText(text) {
  return replaceUnique(
    text,
    [
      {
        name: "skip-metadata 空表或未加载文件时不立即触发兜底",
        from: `    msg.info("收到 skip 元数据, 条目数: " .. n)
    -- 若此前 fnOS 已返回空而元数据晚到，补触发 AniSkip 与 TheIntroDB 兜底
    if pending_aniskip or (not aniskip_intro_applied and not aniskip_outro_applied) then`,
        to: `    msg.info("收到 skip 元数据, 条目数: " .. n)
    -- [lc-2767] 空表（清空残留）或尚未加载文件（path 为空）时不触发兜底，
    -- 避免起播前 IPC 早到触发无效查询或空路径报错；非空元数据已保存在 skip_meta_map，
    -- 待 file-loaded 后由 load_server_config 正常命中。
    local cur_path = mp.get_property("path")
    if n == 0 or not cur_path or cur_path == "" then
        return
    end
    -- 若此前 fnOS 已返回空而元数据晚到，补触发 AniSkip 与 TheIntroDB 兜底
    if pending_aniskip or (not aniskip_intro_applied and not aniskip_outro_applied) then`,
      },
    ],
    "smart_skip/main.lua"
  );
}

function runOnDisk() {
  if (!fs.existsSync(SMART_SKIP_DIR)) {
    console.log(`[patch-smart-skip-nil-guard] 目录不存在，跳过：${SMART_SKIP_DIR}`);
    return;
  }
  const tasks = [
    ["mutils.lua", patchMutilsText],
    ["main.lua", patchMainText],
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
      console.log(`[patch-smart-skip-nil-guard] 已修复：${path.relative(root, abs)}（lc-2767）`);
    } else {
      console.log(`[patch-smart-skip-nil-guard] ${file} 已含 lc-2767，跳过`);
    }
  }
  if (patched === 0) {
    console.log("[patch-smart-skip-nil-guard] 全部文件均已含 lc-2767，跳过");
  }
}

const isMain =
  process.argv[1] &&
  path.resolve(process.argv[1]) === path.resolve(url.fileURLToPath(import.meta.url));

if (isMain) {
  try {
    runOnDisk();
  } catch (err) {
    console.error(`[patch-smart-skip-nil-guard] ${err.message}`);
    process.exit(1);
  }
}
