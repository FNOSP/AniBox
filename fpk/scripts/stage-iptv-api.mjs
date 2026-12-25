#!/usr/bin/env node
// stage-iptv-api.mjs —— 拉取并裁剪 akiralereal/iptv（GPL-3.0）至 fpk/app/iptv_api/。
//
// 目标：
//   1. 为 AniBox FPK 双架构二合一包（amd64 + arm64）准备纯 JS/WASM 跨平台 Node.js 22 运行目录；
//   2. 跳过非运行期大体积目录（Resources/、scripts/、logo-pack/、assets/、web/admin.html 等原生后台），
//      使用轻量 puppeteer 占位模块替代无头浏览器依赖（避免拉取数百 MB Chromium），大幅控制 FPK 体积；
//   3. 幂等注入极简反代前缀钩子（X-Forwarded-Prefix）与 /api/refresh-all 触发端点，
//      确保经 AniBox 主端口 /iptv/* 反向代理后，下发的 M3U / TXT / EPG / HLS / 台标地址全带正确前缀；
//   4. 完整保留上游 LICENSE（GPL-3.0）与 README.md。
//
// 用法：
//   node scripts/stage-iptv-api.mjs [--force]

import { execFileSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const fpkRoot = path.resolve(__dirname, "..");

const REPO_URL = "https://github.com/akiralereal/iptv.git";
const CACHE_DIR = path.join(fpkRoot, ".iptv-api-cache");
const OUT_DIR = path.join(fpkRoot, "app", "iptv_api");
const FORCE = process.argv.includes("--force");

const SPARSE_PATHS = [
  "/*",
  "!/Resources/",
  "!/scripts/",
  "!/logo-pack/",
  "!/assets/",
  "!/.github/",
  "!/docs/",
];

// 运行期必须保留的根目录文件与子目录（明确排除 web/admin.html 等原生后台 HTML）
const ROOT_FILES = [
  "app.js",
  "config.js",
  "built-in-sources.json",
  "IPTV.m3u",
  "IPTV-overseas.m3u",
  "fetchURLByAndroid720p.js",
  "epg-sources.json.example",
  "external-sources.json.example",
  "system-config.json.example",
  "LICENSE",
  "README.md",
];

const RUNTIME_DIRS = [
  "extractors",
  "utils",
  "from-the-web",
  "logo-remote",
];

function run(cmd, args, cwd, extraEnv = {}) {
  console.log(`> ${cmd} ${args.join(" ")}`);
  execFileSync(cmd, args, {
    cwd,
    stdio: "inherit",
    shell: process.platform === "win32",
    env: { ...process.env, ...extraEnv },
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

function installPuppeteerStub() {
  const dir = path.join(OUT_DIR, "node_modules", "puppeteer");
  fs.mkdirSync(dir, { recursive: true });
  fs.writeFileSync(
    path.join(dir, "package.json"),
    JSON.stringify(
      {
        name: "puppeteer",
        version: "0.0.0-anibox-stub",
        type: "module",
        main: "index.js",
      },
      null,
      2,
    ) + "\n",
    "utf8",
  );
  fs.writeFileSync(
    path.join(dir, "index.js"),
    `// AniBox FPK 无头浏览器轻量占位模块：飞牛 NAS 轻量化部署不含 Chromium，
// 仅在使用需要浏览器的极少数模块时抛出明确提示，其余 95%+ API 抓取模块不受影响。
const ERR = '当前飞牛 NAS 内置运行环境未安装 Chromium，网页浏览器抓取/浏览器自动登录不可用';
const stub = {
  executablePath() { return ''; },
  async launch() { throw new Error(ERR); },
  async connect() { throw new Error(ERR); },
};
export const executablePath = stub.executablePath;
export const launch = stub.launch;
export const connect = stub.connect;
export default stub;
`,
    "utf8",
  );
}

// 幂等打入反代前缀钩子与 /api/refresh-all 触发接口
function installRuntimeHooks() {
  // 1) utils/appUtils.js：interfaceStr() 根据 X-Forwarded-Prefix 为 replaceHost 追加反代子路径（如 /iptv）
  const appUtilsPath = path.join(OUT_DIR, "utils", "appUtils.js");
  if (fs.existsSync(appUtilsPath)) {
    let src = fs.readFileSync(appUtilsPath, "utf8");
    const marker = "/* anibox-prefix-hook */";
    if (!src.includes(marker)) {
      const anchor = "  if (accessPrefix !== undefined) {";
      const hook = `  ${marker}
  const forwardedPrefix = String(headers["x-forwarded-prefix"] || "").split(",")[0].trim().replace(/\\/+$/, "");
  if (forwardedPrefix && forwardedPrefix.startsWith("/") && !replaceHost.endsWith(forwardedPrefix)) {
    replaceHost = \`\${replaceHost}\${forwardedPrefix}\`;
  }

  if (accessPrefix !== undefined) {`;
      if (src.includes(anchor)) {
        src = src.replace(anchor, hook);
        fs.writeFileSync(appUtilsPath, src, "utf8");
        console.log("[stage-iptv-api] 已注入 X-Forwarded-Prefix 钩子 -> utils/appUtils.js");
      } else {
        console.warn("[stage-iptv-api] 未命中 utils/appUtils.js 钩子锚点");
      }
    }
  }

  // 2) app.js：originOf() 识别 X-Forwarded-Prefix，且补齐 /api/refresh-all 立即全量更新端点
  const appPath = path.join(OUT_DIR, "app.js");
  if (fs.existsSync(appPath)) {
    let src = fs.readFileSync(appPath, "utf8");
    const originMarker = "/* anibox-origin-prefix-hook */";
    if (!src.includes(originMarker)) {
      const anchor = "  return `${proto}://${requestHost}`";
      const hook = `  ${originMarker}
  const forwardedPrefix = String(req.headers['x-forwarded-prefix'] || '').split(',')[0].trim().replace(/\\/+$/, '')
  const safePrefix = forwardedPrefix && forwardedPrefix.startsWith('/') ? forwardedPrefix : ''
  return \`\${proto}://\${requestHost}\${safePrefix}\``;
      if (src.includes(anchor)) {
        src = src.replace(anchor, hook);
        console.log("[stage-iptv-api] 已注入 originOf 前缀钩子 -> app.js");
      }
    }

    const refreshMarker = "/* anibox-refresh-all-hook */";
    if (!src.includes(refreshMarker)) {
      const anchor = "    if (routePath === '/api/restart' && method === 'POST') {";
      const hook = `    ${refreshMarker}
    if (routePath === '/api/refresh-all' && method === 'POST') {
      printBlue("API: 手动触发全量频道与 EPG 更新")
      update(hours).catch(err => printRed(\`手动全量更新失败: \${err?.message || err}\`))
      res.writeHead(200, { 'Content-Type': 'application/json;charset=UTF-8' })
      res.end(JSON.stringify({ success: true, message: '已在后台开始全量频道与节目单更新' }))
      return
    }

    if (routePath === '/api/restart' && method === 'POST') {`;
      if (src.includes(anchor)) {
        src = src.replace(anchor, hook);
        console.log("[stage-iptv-api] 已注入 /api/refresh-all 钩子 -> app.js");
      }
    }

    fs.writeFileSync(appPath, src, "utf8");
  }
}

function ensureCache() {
  if (!fs.existsSync(path.join(CACHE_DIR, ".git"))) {
    fs.rmSync(CACHE_DIR, { recursive: true, force: true });
    run(
      "git",
      ["clone", "--depth", "1", "--filter=blob:none", "--sparse", REPO_URL, CACHE_DIR],
      fpkRoot,
    );
    run("git", ["sparse-checkout", "set", "--no-cone", ...SPARSE_PATHS], CACHE_DIR);
  } else if (FORCE) {
    run("git", ["pull", "--ff-only"], CACHE_DIR);
  }
}

function main() {
  const readyMarker = path.join(OUT_DIR, "app.js");
  const nodeModulesDir = path.join(OUT_DIR, "node_modules");
  if (!FORCE && fs.existsSync(readyMarker) && fs.existsSync(nodeModulesDir)) {
    installPuppeteerStub();
    installRuntimeHooks();
    console.log(`[stage-iptv-api] 已就绪：${OUT_DIR}（传 --force 可重新同步）`);
    return;
  }

  ensureCache();

  // 1) 重建输出目录
  fs.rmSync(OUT_DIR, { recursive: true, force: true });
  fs.mkdirSync(OUT_DIR, { recursive: true });

  for (const file of ROOT_FILES) {
    const src = path.join(CACHE_DIR, file);
    if (fs.existsSync(src)) {
      fs.copyFileSync(src, path.join(OUT_DIR, file));
    }
  }
  for (const dir of RUNTIME_DIRS) {
    copyDirFiltered(
      path.join(CACHE_DIR, dir),
      path.join(OUT_DIR, dir),
      new Set(["tests", "__tests__"]),
    );
  }

  // 2) 裁剪 package.json：移除 puppeteer（改用轻量纯 JS 占位），保留其余全部纯 JS/WASM 依赖
  const rawPkg = JSON.parse(
    fs.readFileSync(path.join(CACHE_DIR, "package.json"), "utf8"),
  );
  const deps = { ...(rawPkg.dependencies || {}) };
  delete deps.puppeteer;
  const slimPkg = {
    name: rawPkg.name || "iptv",
    version: rawPkg.version || "5.29.0",
    type: rawPkg.type || "module",
    main: "app.js",
    license: rawPkg.license || "GPL-3.0-only",
    dependencies: deps,
  };
  fs.writeFileSync(
    path.join(OUT_DIR, "package.json"),
    JSON.stringify(slimPkg, null, 2) + "\n",
    "utf8",
  );

  // 3) 安装纯 JS/WASM 生产依赖（--ignore-scripts 避免平台原生编译，保证双架构一致）
  run(
    "npm",
    ["install", "--omit=dev", "--no-audit", "--no-fund", "--ignore-scripts"],
    OUT_DIR,
    { PUPPETEER_SKIP_DOWNLOAD: "true" },
  );

  fs.rmSync(path.join(OUT_DIR, "package-lock.json"), { force: true });
  installPuppeteerStub();
  installRuntimeHooks();
  console.log(`[stage-iptv-api] 完成：${OUT_DIR}`);
}

main();
