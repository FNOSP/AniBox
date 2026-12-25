#!/usr/bin/env node
// stage-hongguo-api.mjs —— 拉取并裁剪 sunnysky123/hongguo-web（MIT）至 fpk/app/hongguo_api/。
//
// 目标：
//   1. 为 AniBox FPK 双架构二合一包（amd64 + arm64）准备纯 Node.js 零依赖运行目录；
//   2. 跳过非运行期文件（web/ 原生前端、screenshot/、scripts/、selftest.js、mp4-fixture.js），控制 FPK 体积；
//   3. 幂等打入 keystore 持久化钩子（支持 HONGGUO_KEYS_FILE / HONGGUO_DATA_DIR），
//      使 apikeys.json 与 device_id 持久化在 $TRIM_PKGVAR/hongguo_api_data，覆盖升级零丢失；
//   4. 完整保留上游 LICENSE（MIT）与 package.json（供运行时读取版本号与自动内核更新比对）。
//
// 用法：
//   node scripts/stage-hongguo-api.mjs [--force]

import { execFileSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const fpkRoot = path.resolve(__dirname, "..");

const REPO_URL = "https://github.com/sunnysky123/hongguo-web.git";
const CACHE_DIR = path.join(fpkRoot, ".hongguo-api-cache");
const OUT_DIR = path.join(fpkRoot, "app", "hongguo_api");
const FORCE = process.argv.includes("--force");

const SKIP_SRC_FILES = new Set(["selftest.js", "mp4-fixture.js"]);

function run(cmd, args, cwd) {
  console.log(`> ${cmd} ${args.join(" ")}`);
  execFileSync(cmd, args, {
    cwd,
    stdio: "inherit",
    shell: process.platform === "win32",
  });
}

function copyDirFiltered(src, dst, skipNames = new Set()) {
  if (!fs.existsSync(src)) return;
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

/**
 * 幂等为 server/src/core/keystore.js 打入持久化目录钩子：
 *   优先使用环境变量 HONGGUO_KEYS_FILE；其次若设了 HONGGUO_DATA_DIR，
 *   则把 apikeys.json（含 api_key / admin_token / device_id）存到
 *   path.join(HONGGUO_DATA_DIR, 'apikeys.json')，避免写入只读或升级会被覆盖的安装目录。
 */
export function patchKeystorePersistence(rootDir) {
  const ksPath = path.join(rootDir, "server", "src", "core", "keystore.js");
  if (!fs.existsSync(ksPath)) return;
  let src = fs.readFileSync(ksPath, "utf8");
  const marker = "/* anibox-keystore-path-hook */";
  if (src.includes(marker)) return;

  const target = "const KEYS_FILE = path.join('server', 'config', 'apikeys.json');";
  const replacement = `${marker}
const KEYS_FILE = (() => {
  const direct = (process.env.HONGGUO_KEYS_FILE || '').trim();
  if (direct) return path.resolve(direct);
  const dataDir = (process.env.HONGGUO_DATA_DIR || '').trim();
  if (dataDir) return path.resolve(dataDir, 'apikeys.json');
  return path.join('server', 'config', 'apikeys.json');
})();`;

  if (src.includes(target)) {
    src = src.replace(target, replacement);
    fs.writeFileSync(ksPath, src, "utf8");
    console.log("[stage-hongguo-api] 已注入 keystore 持久化钩子 -> server/src/core/keystore.js");
  } else {
    console.warn("[stage-hongguo-api] 未命中 keystore.js 锚点，保留原实现");
  }
}

function ensureCache() {
  if (!fs.existsSync(path.join(CACHE_DIR, ".git"))) {
    fs.rmSync(CACHE_DIR, { recursive: true, force: true });
    run("git", ["clone", "--depth", "1", REPO_URL, CACHE_DIR], fpkRoot);
  } else if (FORCE) {
    run("git", ["pull", "--ff-only"], CACHE_DIR);
  }
}

function main() {
  const readyMarker = path.join(OUT_DIR, "server", "src", "main.js");
  if (!FORCE && fs.existsSync(readyMarker)) {
    patchKeystorePersistence(OUT_DIR);
    console.log(`[stage-hongguo-api] 已就绪：${OUT_DIR}（传 --force 可重新同步）`);
    return;
  }

  ensureCache();

  fs.rmSync(OUT_DIR, { recursive: true, force: true });
  fs.mkdirSync(OUT_DIR, { recursive: true });

  for (const f of ["package.json", "LICENSE", "README.md"]) {
    const s = path.join(CACHE_DIR, f);
    if (fs.existsSync(s)) fs.copyFileSync(s, path.join(OUT_DIR, f));
  }

  copyDirFiltered(
    path.join(CACHE_DIR, "server", "config"),
    path.join(OUT_DIR, "server", "config"),
    new Set(["apikeys.json"]),
  );
  copyDirFiltered(
    path.join(CACHE_DIR, "server", "src"),
    path.join(OUT_DIR, "server", "src"),
    SKIP_SRC_FILES,
  );

  patchKeystorePersistence(OUT_DIR);
  const pkg = JSON.parse(fs.readFileSync(path.join(OUT_DIR, "package.json"), "utf8"));
  console.log(`[stage-hongguo-api] 完成：${OUT_DIR} (v${pkg.version || "unknown"})`);
}

main();
