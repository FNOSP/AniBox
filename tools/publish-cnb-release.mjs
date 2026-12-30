/**
 * 腾讯 CNB（cnb.cool）Release 自动发版传包工具
 * ---------------------------------------------------------------------------
 * 用法：
 *   node tools/publish-cnb-release.mjs --tag mobile-v1.27 --name "手机端 v1.27" --file "D:\GitHub\AniBox\release\AniBox-1.27.apk" [--body "更新说明"]
 *
 * 凭据读取：自动从 secrets/cnb.local 读取 CNB_TOKEN 与 CNB_REPO（严禁硬编码或打印明文）。
 */

import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const ROOT = path.resolve(__dirname, '..');

function loadCnbConfig() {
  const secretPath = path.join(ROOT, 'secrets', 'cnb.local');
  let token = process.env.CNB_TOKEN || '';
  let repo = process.env.CNB_REPO || '';
  if (fs.existsSync(secretPath)) {
    const raw = fs.readFileSync(secretPath, 'utf8');
    if (!token) token = (raw.match(/^CNB_TOKEN=(.+)$/m)?.[1] || '').trim();
    if (!repo) repo = (raw.match(/^CNB_REPO=(.+)$/m)?.[1] || '').trim();
  }
  if (!token || !repo) {
    throw new Error('缺少 CNB_TOKEN 或 CNB_REPO，请检查 secrets/cnb.local');
  }
  return { token, repo };
}

function parseArgs(argv) {
  const out = {};
  for (let i = 0; i < argv.length; i++) {
    const k = argv[i];
    if (k.startsWith('--')) {
      out[k.slice(2)] = argv[i + 1] ?? '';
      i++;
    }
  }
  return out;
}

async function apiJson(url, { method = 'GET', token, body } = {}) {
  const headers = {
    Authorization: `Bearer ${token}`,
    Accept: 'application/vnd.cnb.api+json',
  };
  let payload;
  if (body !== undefined) {
    headers['Content-Type'] = 'application/json';
    payload = JSON.stringify(body);
  }
  const res = await fetch(url, { method, headers, body: payload });
  const text = await res.text();
  let data = null;
  try {
    data = text ? JSON.parse(text) : null;
  } catch {
    data = { raw: text };
  }
  return { ok: res.ok, status: res.status, data, text };
}

function initEmptyRepoMain({ repo, token, branch = 'main' }) {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'cnb-init-'));
  try {
    execFileSync('git', ['init', '-b', branch], { cwd: tmpDir, stdio: 'pipe' });
    execFileSync('git', ['config', 'user.name', 'AniBox Release'], { cwd: tmpDir, stdio: 'pipe' });
    execFileSync('git', ['config', 'user.email', 'release@anibox.local'], { cwd: tmpDir, stdio: 'pipe' });
    fs.writeFileSync(
      path.join(tmpDir, 'README.md'),
      '# AniBox Releases\n\nAniBox Desktop / Android / Web 国内高速分发仓库。\n',
      'utf8',
    );
    execFileSync('git', ['add', 'README.md'], { cwd: tmpDir, stdio: 'pipe' });
    execFileSync('git', ['commit', '-m', 'chore: init releases repository'], { cwd: tmpDir, stdio: 'pipe' });
    const remoteUrl = `https://cnb:${token}@cnb.cool/${repo}.git`;
    execFileSync('git', ['remote', 'add', 'origin', remoteUrl], { cwd: tmpDir, stdio: 'pipe' });
    execFileSync('git', ['push', '-u', 'origin', branch], { cwd: tmpDir, stdio: 'pipe' });
  } finally {
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
}

async function ensureRelease({ repo, token, tag, name, body, targetCommitish = 'main' }) {
  const base = `https://api.cnb.cool/${repo}/-/releases`;
  const byTag = await apiJson(`${base}/tags/${encodeURIComponent(tag)}`, { token });
  if (byTag.ok && byTag.data && byTag.data.id) {
    return byTag.data;
  }
  const createPayload = {
    tag_name: tag,
    target_commitish: targetCommitish,
    name: name || tag,
    body: body || '',
    draft: false,
    prerelease: false,
  };
  let created = await apiJson(base, { method: 'POST', token, body: createPayload });
  if (!created.ok && created.text.includes('invalid commit revision')) {
    initEmptyRepoMain({ repo, token, branch: targetCommitish });
    created = await apiJson(base, { method: 'POST', token, body: createPayload });
  }
  if (!created.ok || !created.data?.id) {
    throw new Error(`创建 CNB Release 失败 (${created.status}): ${created.text.slice(0, 400)}`);
  }
  // 新建 Release 后短暂等待后端索引同步，避免立刻申请 asset-upload-url 返回瞬时 404
  await new Promise((r) => setTimeout(r, 1200));
  return created.data;
}

async function uploadAsset({ repo, token, releaseId, filePath }) {
  const absPath = path.resolve(filePath);
  if (!fs.existsSync(absPath)) {
    throw new Error(`找不到文件: ${absPath}`);
  }
  const stat = fs.statSync(absPath);
  const fileName = path.basename(absPath);
  const uploadUrlEndpoint = `https://api.cnb.cool/${repo}/-/releases/${releaseId}/asset-upload-url`;

  const req = await apiJson(uploadUrlEndpoint, {
    method: 'POST',
    token,
    body: {
      asset_name: fileName,
      size: stat.size,
      overwrite: true,
    },
  });
  if (!req.ok || !req.data?.upload_url) {
    throw new Error(`申请 CNB 上传地址失败 (${req.status}) [url=${uploadUrlEndpoint}]: ${req.text.slice(0, 400)}`);
  }

  const fileBuf = fs.readFileSync(absPath);
  const putRes = await fetch(req.data.upload_url, {
    method: 'PUT',
    headers: {
      'Content-Type': 'application/octet-stream',
      'Content-Length': String(stat.size),
    },
    body: fileBuf,
  });
  if (!putRes.ok) {
    const errText = await putRes.text().catch(() => '');
    throw new Error(`上传文件至 CNB 对象存储失败 (${putRes.status}): ${errText.slice(0, 300)}`);
  }

  if (req.data.verify_url) {
    const ver = await apiJson(req.data.verify_url, { method: 'POST', token });
    if (!ver.ok) {
      throw new Error(`校验 CNB 资产失败 (${ver.status}): ${ver.text.slice(0, 300)}`);
    }
  }

  return { fileName, size: stat.size };
}

async function pruneOldReleases({ repo, token, prefix, keep = 3 }) {
  if (!prefix || keep <= 0) return [];
  const res = await apiJson(`https://api.cnb.cool/${repo}/-/releases?page=1&page_size=50`, { token });
  if (!res.ok || !Array.isArray(res.data)) return [];
  const matched = res.data.filter((r) => {
    const tag = String(r.tag_name || '');
    if (prefix === 'v') {
      return /^v\d/.test(tag);
    }
    return tag.startsWith(prefix);
  });
  matched.sort((a, b) => String(b.created_at || '').localeCompare(String(a.created_at || '')));
  const toDelete = matched.slice(keep);
  const deleted = [];
  for (const rel of toDelete) {
    if (!rel.id) continue;
    const del = await apiJson(`https://api.cnb.cool/${repo}/-/releases/${rel.id}`, {
      method: 'DELETE',
      token,
    });
    if (del.ok) deleted.push(rel.tag_name || rel.id);
  }
  return deleted;
}

function resolveManifestFileName(tag, explicit) {
  if (explicit) return explicit;
  if (tag.startsWith('mobile-v')) return 'update-mobile.json';
  if (tag.startsWith('web-v')) return 'update-web.json';
  if (tag.startsWith('tv-v')) return 'update-tv.json';
  if (/^v\d/.test(tag)) return 'update-desktop.json';
  return '';
}

function extractVersionFromTagOrFile(tag, fileName) {
  const fromFile = String(fileName || '').match(/(\d+\.\d+(?:\.\d+)?)/);
  if (fromFile && (tag.startsWith('mobile-v') || tag.startsWith('web-v') || tag.startsWith('tv-v'))) {
    return fromFile[1];
  }
  const fromTag = String(tag || '').match(/(\d+\.\d+(?:\.\d+)?)/);
  return fromTag?.[1] || fromFile?.[1] || '';
}

function updateManifestInCnbRepo({ repo, token, manifestFile, manifestData, branch = 'main' }) {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'cnb-manifest-'));
  try {
    const remoteUrl = `https://cnb:${token}@cnb.cool/${repo}.git`;
    execFileSync('git', ['clone', '--depth', '1', '-b', branch, remoteUrl, tmpDir], { stdio: 'pipe' });
    execFileSync('git', ['config', 'user.name', 'AniBox Release'], { cwd: tmpDir, stdio: 'pipe' });
    execFileSync('git', ['config', 'user.email', 'release@anibox.local'], { cwd: tmpDir, stdio: 'pipe' });
    const targetPath = path.join(tmpDir, manifestFile);
    fs.writeFileSync(targetPath, `${JSON.stringify(manifestData, null, 2)}\n`, 'utf8');
    execFileSync('git', ['add', manifestFile], { cwd: tmpDir, stdio: 'pipe' });
    const status = execFileSync('git', ['status', '--porcelain'], { cwd: tmpDir, encoding: 'utf8' }).trim();
    if (!status) {
      return { updated: false, manifestFile };
    }
    execFileSync('git', ['commit', '-m', `chore(manifest): update ${manifestFile} -> ${manifestData.version || manifestData.tag}`], {
      cwd: tmpDir,
      stdio: 'pipe',
    });
    execFileSync('git', ['push', 'origin', branch], { cwd: tmpDir, stdio: 'pipe' });
    return { updated: true, manifestFile };
  } finally {
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
}

async function main() {
  const args = parseArgs(process.argv.slice(2));
  if (!args.tag || !args.file) {
    console.error('用法: node tools/publish-cnb-release.mjs --tag <tag> --file <path> [--name <title>] [--body <notes>] [--manifest <file>] [--prune-prefix <prefix>] [--keep 3] [--skip-manifest]');
    process.exit(1);
  }
  const { token, repo } = loadCnbConfig();
  const rel = await ensureRelease({
    repo,
    token,
    tag: args.tag,
    name: args.name || args.tag,
    body: args.body || '',
  });
  const uploaded = await uploadAsset({
    repo,
    token,
    releaseId: rel.id,
    filePath: args.file,
  });
  const autoPrefix = args['prune-prefix'] || (
    args.tag.startsWith('mobile-v') ? 'mobile-v' :
    args.tag.startsWith('tv-v') ? 'tv-v' :
    args.tag.startsWith('web-v') ? 'web-v' :
    /^v\d/.test(args.tag) ? 'v' : ''
  );
  const keepCount = Math.max(1, parseInt(args.keep || '3', 10) || 3);
  const pruned = autoPrefix
    ? await pruneOldReleases({ repo, token, prefix: autoPrefix, keep: keepCount })
    : [];
  const downloadUrl = `https://cnb.cool/${repo}/-/releases/download/${encodeURIComponent(args.tag)}/${encodeURIComponent(uploaded.fileName)}`;

  let manifestResult = null;
  const manifestFile = args['skip-manifest'] ? '' : resolveManifestFileName(args.tag, args.manifest);
  if (manifestFile) {
    const fileBuf = fs.readFileSync(path.resolve(args.file));
    const sha256 = crypto.createHash('sha256').update(fileBuf).digest('hex').toUpperCase();
    const nowIso = new Date().toISOString();
    const platform = manifestFile === 'update-mobile.json' ? 'mobile'
      : manifestFile === 'update-web.json' ? 'web'
      : manifestFile === 'update-tv.json' ? 'tv'
      : 'desktop';
    const version = extractVersionFromTagOrFile(args.tag, uploaded.fileName);
    const manifestData = {
      platform,
      version,
      tag: args.tag,
      date: nowIso.slice(0, 10),
      // 兼容桌面端 <= v4.8.0 旧客户端（Manifest.date 带 alias="publishedAt"，同传两字段会报 duplicate field 'date'）
      ...(platform === 'desktop' ? {} : { publishedAt: nowIso }),
      type: platform === 'desktop' ? 'full' : undefined,
      file: uploaded.fileName,
      size: uploaded.size,
      sha256,
      downloadUrl,
      patchUrl: platform === 'desktop' ? '' : undefined,
      fallbackUrls: args['fallback-url'] ? [args['fallback-url']] : [],
      htmlUrl: 'https://690075.xyz',
      notes: args.body || '',
    };
    manifestResult = updateManifestInCnbRepo({
      repo,
      token,
      manifestFile,
      manifestData,
    });
  }

  console.log(JSON.stringify({
    ok: true,
    repo,
    tag: args.tag,
    releaseId: rel.id,
    file: uploaded.fileName,
    size: uploaded.size,
    downloadUrl,
    manifest: manifestResult,
    manifestUrl: manifestFile ? `https://cnb.cool/${repo}/-/git/raw/main/${manifestFile}` : '',
    pruned,
  }, null, 2));
}

main().catch((err) => {
  console.error(err.message || err);
  process.exit(1);
});
