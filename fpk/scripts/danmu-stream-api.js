// danmu_api/apis/stream-search-api.js —— AniBox 渐进流式多源搜索与自动匹配聚合扩展。
// 职责：
//   1. GET  /api/stream/search?keyword=...  并发调度全部已启用数据源，哪个源先返回就立即通过 SSE 推送，
//      前端先匹到的先显示，后面匹到的持续去重聚合；全部完成后写入 searchCache 并落盘。
//   2. POST /api/stream/match               先解析文件名并推送识别信息，再按源渐进搜索与提取对应集数候选，
//      首批命中秒级呈现，后续慢源/海外源继续追加聚合；客户端取消时优雅停止推送且已入库结果仍可拉弹幕。
import { Globals, globals } from '../configs/globals.js';
import { getSourceMetaByKey } from '../sources/registry.js';
import { sourceLogContext, runWithHttpCache } from '../utils/http-util.js';
import { simplized } from '../utils/zh-util.js';
import { log } from '../utils/log-util.js';
import {
  getSearchCache,
  setSearchCache,
  updateLocalCaches,
} from '../utils/cache-util.js';
import { parseFileName, extractSeasonNumberFromAnimeTitle } from '../utils/common-util.js';
import { extractTitleSeasonEpisode, getBangumi } from './dandan-api.js';

function writeSseEvent(res, eventName, payload) {
  if (res.writableEnded || res.destroyed) return false;
  try {
    res.write(`event: ${eventName}\ndata: ${JSON.stringify(payload)}\n\n`);
    return true;
  } catch {
    return false;
  }
}

function stripLinksDto(anime) {
  if (!anime || typeof anime !== 'object') return anime;
  const { links, ...pure } = anime;
  return pure;
}

function parseStreamRoute(rawUrl) {
  const url = new URL(rawUrl, 'http://127.0.0.1');
  let pathname = url.pathname.replace(/\/{2,}/g, '/');
  if (pathname.length > 1) pathname = pathname.replace(/\/+$/, '');
  const parts = pathname.split('/').filter(Boolean);
  if (parts.length === 0) return null;

  const isDefaultTok = globals.token === '87654321';
  const first = parts[0];
  let explicitTok = '';
  let subPath = pathname;
  if (first === globals.token || (globals.adminToken && first === globals.adminToken)) {
    explicitTok = first;
    subPath = '/' + parts.slice(1).join('/');
  } else if (isDefaultTok && first === '87654321') {
    explicitTok = first;
    subPath = '/' + parts.slice(1).join('/');
  }

  if (subPath !== '/api/stream/search' && subPath !== '/api/stream/match') {
    return null;
  }

  const authorized =
    Boolean(explicitTok && (explicitTok === globals.token || explicitTok === globals.adminToken)) ||
    (isDefaultTok && !explicitTok);

  return { url, subPath, authorized, explicitTok };
}

async function readJsonBody(req) {
  const chunks = [];
  for await (const chunk of req) chunks.push(chunk);
  const raw = Buffer.concat(chunks).toString('utf8').trim();
  if (!raw) return {};
  return JSON.parse(raw);
}

function cleanQueryTitle(rawTitle) {
  let q = String(rawTitle || '').trim();
  if (!q) return '';
  if (globals.titleNoiseFilter) {
    q = q.replace(globals.titleNoiseFilter, '').trim();
  }
  if (globals.animeTitleSimplified) {
    q = simplized(q);
  }
  return q;
}

async function runSingleSourceSearch(sourceKey, queryTitle, targetSeason) {
  const meta = getSourceMetaByKey(sourceKey);
  if (!meta) return { animes: [], detailStore: new Map(), error: '未注册的数据源' };
  const isolatedAnimes = [];
  const isolatedDetailStore = new Map();
  const args = meta.extraSearchArgs ? [queryTitle, null, null] : [queryTitle];
  const searchResult = await sourceLogContext.run(meta.logName, () => meta.instance.search(...args));
  if (searchResult !== undefined && searchResult !== null) {
    await sourceLogContext.run(meta.logName, () =>
      meta.handleAdapter(
        meta.instance,
        searchResult,
        queryTitle,
        isolatedAnimes,
        isolatedDetailStore,
        targetSeason,
      ),
    );
  }
  return { animes: isolatedAnimes, detailStore: isolatedDetailStore, error: null };
}

function pickBestEpisodeFromList(episodes, targetEpisode) {
  if (!Array.isArray(episodes) || episodes.length === 0) return null;
  if (targetEpisode == null || Number.isNaN(targetEpisode)) {
    return episodes[0];
  }
  const epNum = Number(targetEpisode);
  const exact = episodes.find((e) => Number(e.episodeNumber) === epNum);
  if (exact) return exact;
  const byTitle = episodes.find((e) => {
    const m = String(e.episodeTitle || '').match(/(?:第\s*0*(\d+)\s*[集话期]|EP?\s*0*(\d+))/i);
    if (!m) return false;
    return Number(m[1] || m[2]) === epNum;
  });
  if (byTitle) return byTitle;
  if (epNum >= 1 && epNum <= episodes.length) return episodes[epNum - 1];
  return null;
}

function matchesSeasonHint(animeTitle, targetSeason) {
  if (targetSeason == null || Number.isNaN(targetSeason)) return true;
  const parsed = extractSeasonNumberFromAnimeTitle(String(animeTitle || ''));
  const sNum = parsed && typeof parsed === 'object' ? parsed.season : parsed;
  if (sNum == null || Number.isNaN(Number(sNum))) return Number(targetSeason) <= 1;
  return Number(sNum) === Number(targetSeason);
}

async function resolveMatchesForAnimes(animes, targetSeason, targetEpisode, seenEpIds, maxCount = 6) {
  const matches = [];
  const candidates = animes
    .filter((a) => a && a.animeId)
    .sort((a, b) => {
      const sa = matchesSeasonHint(a.animeTitle, targetSeason) ? 0 : 1;
      const sb = matchesSeasonHint(b.animeTitle, targetSeason) ? 0 : 1;
      return sa - sb;
    })
    .slice(0, maxCount);

  for (const anime of candidates) {
    try {
      const resp = await getBangumi(`/api/v2/bangumi/${anime.animeId}`);
      const data = await resp.json();
      const episodes = data?.bangumi?.episodes || [];
      const ep = pickBestEpisodeFromList(episodes, targetEpisode);
      if (!ep || !ep.episodeId) continue;
      const key = `${anime.animeId}:${ep.episodeId}`;
      if (seenEpIds.has(key)) continue;
      seenEpIds.add(key);
      matches.push({
        episodeId: ep.episodeId,
        animeId: anime.animeId,
        animeTitle: data?.bangumi?.animeTitle || anime.animeTitle || '',
        episodeTitle: ep.episodeTitle || (ep.episodeNumber ? `第 ${ep.episodeNumber} 集` : ''),
        type: anime.type || '',
        typeDescription: anime.typeDescription || anime.source || '',
        shift: 0,
        source: anime.source || '',
      });
    } catch {
      /* 单个候选拉分集失败不影响其余候选 */
    }
  }
  return matches;
}

async function handleStreamSearch(url, res) {
  const rawKeyword = url.searchParams.get('keyword') || '';
  const queryTitle = cleanQueryTitle(rawKeyword);
  const seasonParam = url.searchParams.get('season');
  const targetSeason = seasonParam ? parseInt(seasonParam, 10) : null;

  res.writeHead(200, {
    'Content-Type': 'text/event-stream; charset=utf-8',
    'Cache-Control': 'no-cache, no-transform',
    Connection: 'keep-alive',
    'X-Accel-Buffering': 'no',
  });
  res.flushHeaders?.();

  if (!queryTitle) {
    writeSseEvent(res, 'done', { totalAnimes: 0, doneCount: 0, totalCount: 0, elapsedMs: 0 });
    res.end();
    return;
  }

  let closed = false;
  res.on('close', () => {
    closed = true;
  });

  const startedAt = Date.now();
  const sources = Array.isArray(globals.sourceOrderArr) ? [...globals.sourceOrderArr] : [];

  // 1. 缓存命中直接秒出
  const cacheDetails = new Map();
  const cacheKey = targetSeason !== null ? `${queryTitle}_S${targetSeason}` : queryTitle;
  const cached = getSearchCache(cacheKey, cacheDetails);
  if (Array.isArray(cached) && cached.length > 0) {
    const pureAnimes = cached.map(stripLinksDto);
    writeSseEvent(res, 'start', { query: queryTitle, sources, totalCount: sources.length, fromCache: true });
    writeSseEvent(res, 'batch', {
      source: 'cache',
      label: '缓存命中',
      status: 'hit',
      elapsedMs: Math.max(1, Date.now() - startedAt),
      addedCount: pureAnimes.length,
      animes: pureAnimes,
      doneCount: sources.length,
      totalCount: sources.length,
      pending: [],
      fromCache: true,
    });
    writeSseEvent(res, 'done', {
      totalAnimes: pureAnimes.length,
      doneCount: sources.length,
      totalCount: sources.length,
      elapsedMs: Math.max(1, Date.now() - startedAt),
      fromCache: true,
    });
    res.end();
    return;
  }

  writeSseEvent(res, 'start', {
    query: queryTitle,
    sources,
    totalCount: sources.length,
    fromCache: false,
  });

  const seenAnimeIds = new Set();
  const mergedAnimes = [];
  const mergedDetailStore = new Map();
  const pendingSet = new Set(sources);
  let doneCount = 0;

  await runWithHttpCache(async () => {
    const tasks = sources.map(async (sourceKey) => {
      const sStart = Date.now();
      const meta = getSourceMetaByKey(sourceKey);
      const label = meta?.displayName || sourceKey;
      try {
        const { animes, detailStore } = await runSingleSourceSearch(
          sourceKey,
          queryTitle,
          targetSeason,
        );
        const fresh = [];
        for (const anime of animes) {
          if (!anime || seenAnimeIds.has(anime.animeId)) continue;
          seenAnimeIds.add(anime.animeId);
          mergedAnimes.push(anime);
          fresh.push(stripLinksDto(anime));
        }
        for (const [k, v] of detailStore) {
          if (!mergedDetailStore.has(k)) mergedDetailStore.set(k, v);
        }
        pendingSet.delete(sourceKey);
        doneCount++;
        if (!closed) {
          writeSseEvent(res, 'batch', {
            source: sourceKey,
            label,
            status: fresh.length > 0 ? 'hit' : 'empty',
            elapsedMs: Math.max(1, Date.now() - sStart),
            addedCount: fresh.length,
            animes: fresh,
            doneCount,
            totalCount: sources.length,
            pending: [...pendingSet],
          });
        }
      } catch (err) {
        pendingSet.delete(sourceKey);
        doneCount++;
        log('warn', `[stream-search] 源 ${sourceKey} 检索失败: ${err?.message || err}`);
        if (!closed) {
          writeSseEvent(res, 'batch', {
            source: sourceKey,
            label,
            status: 'error',
            error: err?.message || String(err),
            elapsedMs: Math.max(1, Date.now() - sStart),
            addedCount: 0,
            animes: [],
            doneCount,
            totalCount: sources.length,
            pending: [...pendingSet],
          });
        }
      }
    });

    await Promise.allSettled(tasks);
  });

  if (mergedAnimes.length > 0) {
    try {
      setSearchCache(cacheKey, mergedAnimes, mergedDetailStore);
      if (globals.localCacheValid) {
        void updateLocalCaches().catch(() => {});
      }
    } catch {
      /* ignore cache write failure */
    }
  }

  if (!closed) {
    writeSseEvent(res, 'done', {
      totalAnimes: mergedAnimes.length,
      doneCount,
      totalCount: sources.length,
      elapsedMs: Math.max(1, Date.now() - startedAt),
    });
    res.end();
  }
}

async function handleStreamMatch(req, res) {
  let body = {};
  try {
    body = await readJsonBody(req);
  } catch {
    res.writeHead(400, { 'Content-Type': 'application/json; charset=utf-8' });
    res.end(JSON.stringify({ success: false, errorMessage: 'Invalid JSON body' }));
    return;
  }

  const fileName = String(body.fileName || '').trim();
  if (!fileName) {
    res.writeHead(400, { 'Content-Type': 'application/json; charset=utf-8' });
    res.end(JSON.stringify({ success: false, errorMessage: 'Missing fileName' }));
    return;
  }

  res.writeHead(200, {
    'Content-Type': 'text/event-stream; charset=utf-8',
    'Cache-Control': 'no-cache, no-transform',
    Connection: 'keep-alive',
    'X-Accel-Buffering': 'no',
  });
  res.flushHeaders?.();

  let closed = false;
  res.on('close', () => {
    closed = true;
  });

  const startedAt = Date.now();
  const { cleanFileName } = parseFileName(fileName);
  const parsed = await extractTitleSeasonEpisode(cleanFileName);
  const queryTitle = cleanQueryTitle(parsed.title || cleanFileName);
  const targetSeason = parsed.season ?? null;
  const targetEpisode = parsed.episode ?? null;
  const sources = Array.isArray(globals.sourceOrderArr) ? [...globals.sourceOrderArr] : [];

  writeSseEvent(res, 'parsed', {
    fileName,
    title: queryTitle,
    season: targetSeason,
    episode: targetEpisode,
    year: parsed.year ?? null,
    sources,
    totalCount: sources.length,
  });

  if (!queryTitle) {
    writeSseEvent(res, 'done', { totalMatches: 0, doneCount: 0, totalCount: 0, elapsedMs: 0 });
    res.end();
    return;
  }

  const seenAnimeIds = new Set();
  const seenMatchKeys = new Set();
  let totalMatches = 0;

  // 1. 优先命中已有搜索缓存，秒级推送首批匹配
  const cacheDetails = new Map();
  const cacheKey = targetSeason !== null ? `${queryTitle}_S${targetSeason}` : queryTitle;
  const cached = getSearchCache(cacheKey, cacheDetails) || getSearchCache(queryTitle, cacheDetails);
  if (Array.isArray(cached) && cached.length > 0) {
    const hits = await resolveMatchesForAnimes(cached, targetSeason, targetEpisode, seenMatchKeys, 8);
    totalMatches += hits.length;
    if (!closed) {
      writeSseEvent(res, 'match', {
        source: 'cache',
        label: '缓存命中',
        status: hits.length > 0 ? 'hit' : 'empty',
        elapsedMs: Math.max(1, Date.now() - startedAt),
        matches: hits,
        doneCount: sources.length,
        totalCount: sources.length,
        pending: [],
        fromCache: true,
      });
      writeSseEvent(res, 'done', {
        totalMatches,
        doneCount: sources.length,
        totalCount: sources.length,
        elapsedMs: Math.max(1, Date.now() - startedAt),
        fromCache: true,
      });
      res.end();
    }
    return;
  }

  // 2. 未命中缓存：逐源并发检索，谁先匹配到谁先推送显示，慢源后续聚合补充
  const mergedAnimes = [];
  const mergedDetailStore = new Map();
  const pendingSet = new Set(sources);
  let doneCount = 0;

  await runWithHttpCache(async () => {
    const tasks = sources.map(async (sourceKey) => {
      const sStart = Date.now();
      const meta = getSourceMetaByKey(sourceKey);
      const label = meta?.displayName || sourceKey;
      try {
        const { animes, detailStore } = await runSingleSourceSearch(
          sourceKey,
          queryTitle,
          targetSeason,
        );
        const freshAnimes = [];
        for (const anime of animes) {
          if (!anime || seenAnimeIds.has(anime.animeId)) continue;
          seenAnimeIds.add(anime.animeId);
          mergedAnimes.push(anime);
          freshAnimes.push(anime);
        }
        for (const [k, v] of detailStore) {
          if (!mergedDetailStore.has(k)) mergedDetailStore.set(k, v);
        }
        const hits =
          !closed && freshAnimes.length > 0
            ? await resolveMatchesForAnimes(
                freshAnimes,
                targetSeason,
                targetEpisode,
                seenMatchKeys,
                4,
              )
            : [];
        totalMatches += hits.length;
        pendingSet.delete(sourceKey);
        doneCount++;
        if (!closed) {
          writeSseEvent(res, 'match', {
            source: sourceKey,
            label,
            status: hits.length > 0 ? 'hit' : 'empty',
            elapsedMs: Math.max(1, Date.now() - sStart),
            matches: hits,
            doneCount,
            totalCount: sources.length,
            pending: [...pendingSet],
          });
        }
      } catch (err) {
        pendingSet.delete(sourceKey);
        doneCount++;
        log('warn', `[stream-match] 源 ${sourceKey} 匹配失败: ${err?.message || err}`);
        if (!closed) {
          writeSseEvent(res, 'match', {
            source: sourceKey,
            label,
            status: 'error',
            error: err?.message || String(err),
            elapsedMs: Math.max(1, Date.now() - sStart),
            matches: [],
            doneCount,
            totalCount: sources.length,
            pending: [...pendingSet],
          });
        }
      }
    });

    await Promise.allSettled(tasks);
  });

  if (mergedAnimes.length > 0) {
    try {
      setSearchCache(cacheKey, mergedAnimes, mergedDetailStore);
      if (globals.localCacheValid) {
        void updateLocalCaches().catch(() => {});
      }
    } catch {
      /* ignore */
    }
  }

  if (!closed) {
    writeSseEvent(res, 'done', {
      totalMatches,
      doneCount,
      totalCount: sources.length,
      elapsedMs: Math.max(1, Date.now() - startedAt),
    });
    res.end();
  }
}

export async function handleStreamRequest(req, res, env) {
  Globals.init(env);
  const route = parseStreamRoute(req.url || '/');
  if (!route) return false;
  if (!route.authorized) {
    res.writeHead(401, { 'Content-Type': 'application/json; charset=utf-8' });
    res.end(JSON.stringify({ errorCode: 401, success: false, errorMessage: 'Unauthorized' }));
    return true;
  }
  if (route.subPath === '/api/stream/search' && req.method === 'GET') {
    await handleStreamSearch(route.url, res);
    return true;
  }
  if (route.subPath === '/api/stream/match' && req.method === 'POST') {
    await handleStreamMatch(req, res);
    return true;
  }
  res.writeHead(405, { 'Content-Type': 'application/json; charset=utf-8' });
  res.end(JSON.stringify({ success: false, errorMessage: 'Method not allowed' }));
  return true;
}
