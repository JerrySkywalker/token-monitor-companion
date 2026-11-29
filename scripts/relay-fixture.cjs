'use strict';

// Starts the pinned upstream runtimes with deterministic synthetic producer data.
const assert = require('node:assert/strict');
const { mkdirSync } = require('node:fs');
const { join, resolve } = require('node:path');
const { randomUUID } = require('node:crypto');

const [officialPath, forkPath, outputPath] = process.argv.slice(2).map(value => resolve(value));
const secret = process.env.TMCOMP_FIXTURE_SECRET;
if (!officialPath || !forkPath || !outputPath || !secret) {
  throw new Error('Supply official and fork source paths, an output directory and TMCOMP_FIXTURE_SECRET');
}
mkdirSync(outputPath, { recursive: true });
process.chdir(outputPath);
const headers = { authorization: 'Bearer ' + secret, 'content-type': 'application/json', 'x-token-monitor-fixed-ranges': '1' };
const dayMs = 86_400_000;
const date = offset => new Date(Date.now() + offset * dayMs).toISOString().slice(0, 10);

const port = { node: 17780, worker: 17781, fork: 17782 };
const endpoints = Object.fromEntries(Object.entries(port).map(([key, value]) => [key, 'http://127.0.0.1:' + value]));
const stops = [];
const { encodeFixedRangeSnapshot } = require(join(officialPath, 'src/shared/fixedRangeSync'));
const { projectPageUpload } = require(join(officialPath, 'src/shared/projectPageClient'));
const { mergePeriods } = require(join(officialPath, 'src/shared/usage'));

async function send(base, path, method = 'GET', body) {
  const response = await fetch(base + path, {
    method, headers, body: body === undefined ? undefined : JSON.stringify(body),
    signal: AbortSignal.timeout(20_000),
  });
  const value = await response.json();
  assert.ok(response.ok, method + ' ' + path.split('?')[0] + ' got ' + response.status);
  return value;
}

function session(client, id, tokens, model) {
  return {
    client, sessionId: id, totalTokens: tokens, projectId: 'project-alpha', projectLabel: 'Fixture Alpha',
    inputTokens: tokens - 13, outputTokens: 10, cacheReadTokens: 3, cacheWriteTokens: 0,
    lastUsedAt: new Date().toISOString(), startedAt: new Date(Date.now() - 30_000).toISOString(),
    costUsd: 0.12, timedOutputTokens: 10, timedDurationMs: 2_000,
    models: { [model]: tokens }, modelCosts: { [model]: 0.12 }, latestModel: model,
    modelTokenComponents: { [model]: { totalTokens: tokens, inputTokens: tokens - 13,
      outputTokens: 10, cacheReadTokens: 3, cacheWriteTokens: 0 } },
    contextTokens: 500, contextWindow: 4096,
  };
}

function seedRecord(deviceId, multiplier) {
  const observedAt = new Date().toISOString();
  const sessions = {
    'codex:fixture-codex': session('codex', 'fixture-codex', 51 * multiplier, 'fixture-codex-model'),
    'antigravity:fixture-agy': session('antigravity', 'fixture-agy', 72 * multiplier, 'fixture-gemini-model'),
    'cursor:fixture-cursor': session('cursor', 'fixture-cursor', 92 * multiplier, 'fixture-cursor-model'),
  };
  const fullToday = { totalTokens: 215 * multiplier, costUsd: 0.36, sessions,
    clients: { codex: 51 * multiplier, antigravity: 72 * multiplier, cursor: 92 * multiplier },
    models: Object.fromEntries(Object.values(sessions).map(row => [row.latestModel, row.totalTokens])),
    timedOutputTokens: 30, timedDurationMs: 6_000, outputTokens: 30,
    modelThroughput: { 'fixture-codex-model': { timedOutputTokens: 10, timedDurationMs: 2_000, timedTokens: 35 } },
  };
  const yesterday = { totalTokens: 44 * multiplier, costUsd: 0.30, clients: { opencode: 44 * multiplier },
    sessions: { 'opencode:fixture-yesterday': session('opencode', 'fixture-yesterday', 44 * multiplier, 'fixture-open-model') } };
  const dailySessionPeriods = Object.fromEntries(Array.from({ length: 31 }, (_, i) =>
    [date(-i), i === 0 ? fullToday : i === 1 ? yesterday : { totalTokens: 0, costUsd: 0 }]));
  const today = { ...fullToday, sessions: { 'codex:fixture-codex': sessions['codex:fixture-codex'] } };
  const month = mergePeriods(...Object.entries(dailySessionPeriods).filter(([key]) => key.slice(0, 7) === date(0).slice(0, 7))
    .map(([, value]) => value));
  const projects = {
    'project-alpha': { label: 'Fixture Alpha', totalTokens: 215 * multiplier, costUsd: 0.36, clients: fullToday.clients },
    'project-omega': { label: 'Fixture Omega', totalTokens: 44 * multiplier, costUsd: 0.30, clients: yesterday.clients },
  };
  const allTime = { totalTokens: 259 * multiplier, costUsd: 0.66, projects };
  const projectPages = projectPageUpload({ allTime, projectsEnabled: true });
  const record = { deviceId, hostname: deviceId, osName: 'Fixture OS', osVersion: '1', updatedAt: observedAt,
    syncUploadIntervalMs: 60_000, projectsEnabled: true, today, month,
    allTime: { ...allTime, projects: undefined }, allTimeProjectsRevision: projectPages.revision,
    allTimeProjectsOmitted: true, sessionDetailsOmitted: { today: 2 },
    periodWindows: { today: { key: date(0), endsAt: date(1) + 'T00:00:00Z' }, timeZone: 'UTC' },
    history: {
      daily: [{ date: date(-1), tokens: 44 * multiplier, cost: 0.30, activeTimeMs: 61000 }],
      dailyTotals: [{ date: date(-1), tokens: 44 * multiplier, cost: 0.30 }],
      monthly: [{ month: date(-1).slice(0, 7), tokens: 44 * multiplier, cost: 0.30 }],
      summary: { totalTokens: 44 * multiplier, totalCost: 0.3, activeDays: 1, activeDaysComplete: true },
    },
    limits: { updatedAt: observedAt, providers: [
      { provider: 'codex', status: 'ok', accountKey: 'fixture-codex-account', planLabel: 'Fixture Plus',
        updatedAt: observedAt, windows: [{ label: '5-hour', kind: 'session', remainingPercent: 72, limitId: 'fixture-five' }] },
      { provider: 'opencode', status: 'ok', accountKey: 'fixture-open-account', updatedAt: observedAt,
        windows: [{ label: 'Zen', kind: 'billing', metric: 'credits', remaining: 23.5, currency: 'USD', productId: 'zen' }] },
    ] },
  };
  return { record, fullToday, dailySessionPeriods, projectPages };
}

async function seedOfficial(key, devices) {
  const base = endpoints[key];
  for (const [deviceId, multiplier] of devices) {
    const { record, dailySessionPeriods, projectPages } = seedRecord(deviceId, multiplier);
    const acknowledged = await send(base, '/api/ingest', 'POST', record);
    assert.equal(acknowledged.fixedRanges, 1);
    const { ranges, pages } = encodeFixedRangeSnapshot({ ...record, dailySessionPeriods }, { maxPageBytes: 1300 });
    const revision = randomUUID();
    for (const [page, rows] of pages.entries()) {
      await send(base, '/api/fixed-ranges?deviceId=' + deviceId, 'PUT', {
        revision, observedAt: record.updatedAt, page, rows, ...(page ? {} : { ranges, totalPages: pages.length }),
      });
    }
    for (const [page, row] of projectPages.rows.entries()) {
      await send(base, '/api/all-time-projects?deviceId=' + deviceId, 'PUT', {
        revision: projectPages.revision, page, pageCount: projectPages.rows.length, rows: [row],
      });
    }
    const fixed = await send(base, '/api/fixed-ranges?deviceId=' + deviceId + '&daily=1');
    assert.equal(fixed.revision, revision);
    const projects = await send(base, '/api/all-time-projects?deviceId=' + deviceId);
    assert.equal(projects.pageCount, 2);
  }
  await send(base, '/api/sync/settings/modelAliases', 'PUT',
    { baseRevision: 0, value: { modelAliases: { 'fixture-codex-model': 'fixture-alias' }, modelAliasGrouping: 'duplicates' } });
  await send(base, '/api/sync/settings/customPricing', 'PUT',
    { baseRevision: 0, value: [{ modelId: 'fixture-codex-model', inputPerM: 1.2, outputPerM: 5 }] });
}

async function startNode(root, key, options = {}) {
  const { createHub } = require(join(root, 'src/hub/server'));
  const hub = createHub({
    host: '127.0.0.1', port: port[key], secret, deployment: 'standalone',
    dataFile: join(outputPath, key + '-' + randomUUID() + '.json'), ...options,
  });
  await hub.start();
  stops.push(() => hub.stop());
  return hub;
}

async function startWorker() {
  const { Miniflare, convertV4MiniflareOptions } = require(join(officialPath, 'worker/node_modules/miniflare'));
  const { build } = require(join(officialPath, 'worker/node_modules/esbuild'));
  const bundle = await build({ entryPoints: [join(officialPath, 'worker/src/index.js')],
    bundle: true, write: false, format: 'esm', target: 'es2022' });
  const options = {
    host: '127.0.0.1', port: port.worker, compatibilityDate: '2025-05-01',
    modules: true, script: bundle.outputFiles[0].text,
    durableObjects: { HUB: 'HubDO' },
    bindings: { TOKEN_MONITOR_SECRET: secret, PUBLIC_STATS_ENABLED: '1', STALE_AFTER_MS: '6000000' },
  };
  const worker = new Miniflare(convertV4MiniflareOptions ? convertV4MiniflareOptions(options) : options);
  stops.push(() => worker.dispose());
  await worker.ready;
}

async function startFork() {
  const hub = await startNode(forkPath, 'fork', {
    sessionConversations: true, approvalAlerts: true,
    allowedHosts: ['127.0.0.1', '10.0.2.2'],
    reportsDir: join(outputPath, 'reports'),
  });
  const { record, fullToday } = seedRecord('fork-fixture', 10);
  const payload = { ...record, today: fullToday, sessionDetailsOmitted: undefined };
  hub.ingest(payload);
  const { createSessionConversationClient } = require(join(forkPath, 'src/shared/sessionConversationClient'));
  const revision = 'a'.repeat(24);
  const reader = createSessionConversationClient({ hubUrl: endpoints.fork, secret, deviceId: payload.deviceId,
    read: async request => ({
      revision, nextCursor: request.cursor ? '' : revision + ':1', incomplete: false,
      messages: request.cursor
        ? [{ id: '1.0', role: 'assistant', text: 'Synthetic page two', kind: 'message', timestamp: '' }]
        : [{ id: '0.0', role: 'user', text: 'Synthetic conversation opening', kind: 'message', timestamp: '' }],
    }), retryMs: 20 });
  reader.update(payload);
  reader.start();
  stops.unshift(() => reader.stop());
  hub.generateReport({ granularity: 'daily', periodKey: date(0), timeZone: 'UTC' });
  await send(endpoints.fork, '/api/antigravity-manager/snapshot', 'PUT', {
    deviceId: payload.deviceId, hostname: 'Fixture quota source',
    accounts: [{ id: 'fixture-ag-account', name: 'Fixture AG account', subscriptionTier: 'PRO',
      quota: { groups: [{ displayName: 'Fixture model family', buckets: [
        { window: '5h', displayName: 'Short', remainingFraction: 0 },
        { window: 'weekly', displayName: 'Week', remainingFraction: 0.8 },
      ] }] } }],
  });
  await send(endpoints.fork, '/api/reports');
  await send(endpoints.fork, '/api/antigravity-manager');
}

async function shutdown() {
  await Promise.allSettled(stops.map(stop => Promise.resolve().then(stop)));
  process.exit();
}
process.on('SIGINT', shutdown);
process.on('SIGTERM', shutdown);

async function main() {
  await startNode(officialPath, 'node');
  await seedOfficial('node', [['fixture-alpha', 1], ['fixture-beta', 2]]);
  await startWorker();
  await seedOfficial('worker', [['fixture-worker', 11]]);
  await startFork();
  console.log('READY Node, Worker and AoXIUy fixture runtimes');
}
main().catch(error => {
  console.error(error.message);
  process.exit(1);
});
