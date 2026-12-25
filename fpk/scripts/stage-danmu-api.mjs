#!/usr/bin/env node
// stage-danmu-api.mjs —— 拉取并裁剪 huangxd-/danmu_api（AGPL-3.0）至 fpk/app/danmu_api/。
//
// 目标：
//   1. 为 AniBox FPK 双架构二合一包（amd64 + arm64）准备纯 JS 跨平台运行时目录；
//   2. 剔除仅用于构建 Forward Widget 的原生二进制依赖（esbuild）与测试目录，
//      确保产物可在飞牛 fnOS 的 nodejs_v22（任意 CPU 架构）上直接启动；
//   3. 完整保留上游 LICENSE（AGPL-3.0）与 config/.env.example。
//
// 用法：
//   node scripts/stage-danmu-api.mjs [--force]

import { execFileSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const fpkRoot = path.resolve(__dirname, "..");

const REPO_URL = "https://github.com/huangxd-/danmu_api.git";
const CACHE_DIR = path.join(fpkRoot, ".danmu-api-cache");
const OUT_DIR = path.join(fpkRoot, "app", "danmu_api");
const FORCE = process.argv.includes("--force");

function run(cmd, args, cwd) {
  console.log(`> ${cmd} ${args.join(" ")}`);
  execFileSync(cmd, args, {
    cwd,
    stdio: "inherit",
    shell: process.platform === "win32",
  });
}

function copyDirFiltered(src, dst, skipNames = new Set()) {
  fs.mkdirSync(dst, { recursive: true });
  for (const entry of fs.readdirSync(src, { withFileTypes: true })) {
    if (skipNames.has(entry.name)) continue;
    const s = path.join(src, entry.name);
    const d = path.join(dst, entry.name);
    if (entry.isDirectory()) {
      copyDirFiltered(s, d, skipNames);
    } else if (entry.isFile()) {
      fs.copyFileSync(s, d);
    }
  }
}

function installStreamExtension() {
  const srcExt = path.join(__dirname, "danmu-stream-api.js");
  const dstExt = path.join(OUT_DIR, "danmu_api", "apis", "stream-search-api.js");
  const serverPath = path.join(OUT_DIR, "danmu_api", "server.js");
  if (!fs.existsSync(srcExt) || !fs.existsSync(serverPath)) return;

  fs.mkdirSync(path.dirname(dstExt), { recursive: true });
  fs.copyFileSync(srcExt, dstExt);

  let serverSrc = fs.readFileSync(serverPath, "utf8");
  const importLine = "import { handleStreamRequest } from './apis/stream-search-api.js';";
  if (!serverSrc.includes(importLine)) {
    const anchor = "import { handleRequestWithTrace } from './worker.js';";
    if (serverSrc.includes(anchor)) {
      serverSrc = serverSrc.replace(anchor, `${anchor}\n${importLine}`);
    } else {
      serverSrc = `${importLine}\n${serverSrc}`;
    }
  }
  const hookMarker = "/* anibox-stream-hook */";
  if (!serverSrc.includes(hookMarker)) {
    const handlerAnchor = "return http.createServer(async (req, res) => {\n    try {";
    const handlerAnchorCRLF = "return http.createServer(async (req, res) => {\r\n    try {";
    const replacement =
      "return http.createServer(async (req, res) => {\n    try {\n      " +
      `${hookMarker} if (await handleStreamRequest(req, res, process.env)) return;`;
    if (serverSrc.includes(handlerAnchor)) {
      serverSrc = serverSrc.replace(handlerAnchor, replacement);
    } else if (serverSrc.includes(handlerAnchorCRLF)) {
      serverSrc = serverSrc.replace(handlerAnchorCRLF, replacement);
    }
  }
  fs.writeFileSync(serverPath, serverSrc, "utf8");
  console.log(`[stage-danmu-api] 已同步渐进流式聚合扩展 -> ${dstExt}`);
}

function main() {
  const readyMarker = path.join(OUT_DIR, "danmu_api", "server.js");
  const nodeModulesDir = path.join(OUT_DIR, "node_modules");
  if (!FORCE && fs.existsSync(readyMarker) && fs.existsSync(nodeModulesDir)) {
    installStreamExtension();
    console.log(`[stage-danmu-api] 已就绪：${OUT_DIR}（传 --force 可重新同步）`);
    return;
  }

  // 1) 克隆或更新上游缓存
  if (!fs.existsSync(path.join(CACHE_DIR, ".git"))) {
    fs.rmSync(CACHE_DIR, { recursive: true, force: true });
    run("git", ["clone", "--depth", "1", REPO_URL, CACHE_DIR], fpkRoot);
  } else if (FORCE) {
    run("git", ["pull", "--ff-only"], CACHE_DIR);
  }

  // 2) 重建输出目录
  fs.rmSync(OUT_DIR, { recursive: true, force: true });
  fs.mkdirSync(OUT_DIR, { recursive: true });

  // 复制核心源码（跳过 tests 目录）
  copyDirFiltered(
    path.join(CACHE_DIR, "danmu_api"),
    path.join(OUT_DIR, "danmu_api"),
    new Set(["tests"]),
  );

  // 复制 config 示例（不带任何个人 .env）
  const cfgSrc = path.join(CACHE_DIR, "config");
  if (fs.existsSync(cfgSrc)) {
    copyDirFiltered(cfgSrc, path.join(OUT_DIR, "config"), new Set([".env"]));
  }

  // 保留 AGPL-3.0 许可证与 README
  for (const doc of ["LICENSE", "README.md"]) {
    const srcDoc = path.join(CACHE_DIR, doc);
    if (fs.existsSync(srcDoc)) {
      fs.copyFileSync(srcDoc, path.join(OUT_DIR, doc));
    }
  }

  // 3) 裁剪 package.json：移除仅构建期使用的 esbuild（含平台原生二进制，破坏双架构兼容）
  const rawPkg = JSON.parse(
    fs.readFileSync(path.join(CACHE_DIR, "package.json"), "utf8"),
  );
  const deps = { ...(rawPkg.dependencies || {}) };
  delete deps.esbuild;
  const slimPkg = {
    name: rawPkg.name || "danmu-api-server",
    version: rawPkg.version || "1.0.0",
    type: rawPkg.type || "module",
    main: rawPkg.main || "danmu_api/server.js",
    license: "AGPL-3.0",
    dependencies: deps,
  };
  fs.writeFileSync(
    path.join(OUT_DIR, "package.json"),
    JSON.stringify(slimPkg, null, 2) + "\n",
    "utf8",
  );

  // 4) 安装纯 JS 生产依赖（--ignore-scripts 避免任何平台原生编译）
  run(
    "npm",
    ["install", "--omit=dev", "--no-audit", "--no-fund", "--ignore-scripts"],
    OUT_DIR,
  );

  // 清理多余缓存文件
  fs.rmSync(path.join(OUT_DIR, "package-lock.json"), { force: true });
  installStreamExtension();
  console.log(`[stage-danmu-api] 完成：${OUT_DIR}`);
}

main();
