// Live end-to-end smoke test for the installed DSH Host plugin.
// Usage: node scripts/bridge-smoke.mjs [--live]
// Without --live it only performs non-model protocol checks.
// Evidence contains no credentials or authorization headers.
import { mkdir, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const pluginDir = path.resolve(here, '..');
const base = process.env.BRIDGE_URL || 'http://127.0.0.1:11435';
const live = process.argv.includes('--live');
const PRIMARY = '请用一句中文回答：声谈测试是否成功？';
const ARITHMETIC = '请只用阿拉伯数字回答：17 加 25 等于多少？';
const ENGLISH = '请只回答一个英文单词：苹果的英文是什么？';

async function call(method, route, { rawBody, jsonBody, headers = {}, timeoutMs = 180000 } = {}) {
  const started = performance.now();
  const init = { method, headers: { Accept: 'application/json', ...headers }, redirect: 'manual' };
  if (rawBody !== undefined) {
    init.body = rawBody;
  } else if (jsonBody !== undefined) {
    init.body = JSON.stringify(jsonBody);
    init.headers['Content-Type'] = 'application/json; charset=utf-8';
  }
  let response;
  let text = '';
  try {
    response = await fetch(base + route, { ...init, signal: AbortSignal.timeout(timeoutMs) });
    text = await response.text();
  } catch (error) {
    return { method, route, networkError: String(error?.message ?? error), elapsedMs: Math.round(performance.now() - started) };
  }
  let json = null;
  try { json = JSON.parse(text); } catch { /* keep raw text for diagnostics */ }
  const pick = (name) => response.headers.get(name);
  return {
    method,
    route,
    status: response.status,
    elapsedMs: Math.round(performance.now() - started),
    headers: {
      'content-type': pick('content-type'),
      'cache-control': pick('cache-control'),
      'x-dsh-protocol': pick('x-dsh-protocol'),
      'x-dsh-session-id': pick('x-dsh-session-id'),
    },
    json,
    ...(json === null ? { rawText: text.slice(0, 500) } : {}),
  };
}

function validateCompletion(response, prompt) {
  const failures = [];
  const check = (condition, label) => { if (!condition) failures.push(label); };
  const json = response.json;
  check(response.status === 200, 'HTTP status 200');
  check(response.headers['content-type'] === 'application/json; charset=utf-8', 'content-type JSON UTF-8');
  check(response.headers['x-dsh-protocol'] === 'a2ui/1', 'X-DSH-Protocol a2ui/1');
  check(typeof response.headers['x-dsh-session-id'] === 'string' && response.headers['x-dsh-session-id'].startsWith('session-'), 'X-DSH-Session-Id real DSH id');
  check(json?.object === 'chat.completion', 'object chat.completion');
  check(typeof json?.id === 'string' && json.id.startsWith('chatcmpl-'), 'completion id');
  check(typeof json?.created === 'number', 'created unix seconds');
  check(typeof json?.model === 'string' && json.model.length > 0, 'actual model');
  check(Array.isArray(json?.choices) && json.choices.length === 1, 'one choice');
  const choice = json?.choices?.[0];
  check(choice?.index === 0, 'choice index 0');
  check(choice?.message?.role === 'assistant', 'assistant role');
  check(typeof choice?.message?.content === 'string', 'content is JSON string');
  check(choice?.finish_reason === 'stop' || choice?.finish_reason === 'length', 'finish_reason standard');
  let envelope = null;
  try { envelope = JSON.parse(choice?.message?.content); } catch { failures.push('content parses as JSON'); }
  check(envelope?.f300 === 'a2ui/1', 'envelope f300 a2ui/1');
  check(typeof envelope?.speak === 'string' && envelope.speak.length > 0, 'speak non-blank');
  check(envelope?.speak === envelope?.speak?.trim(), 'speak trimmed');
  check(Array.isArray(envelope?.messages) && envelope.messages.length === 1, 'exactly one A2UI message');
  const message = envelope?.messages?.[0];
  check(message?.version === '1.0', 'surface version 1.0');
  check(typeof message?.createSurface?.surfaceId === 'string' && message.createSurface.surfaceId.startsWith('dsh-'), 'surfaceId dsh-unique');
  check(message?.createSurface?.catalogId === 'https://f300.aiptt.local/catalogs/voice/v1/catalog.json', 'voice catalog id');
  const components = message?.createSurface?.components;
  check(Array.isArray(components) && components.length === 1, 'one component');
  const root = components?.[0];
  check(root?.id === 'root', 'root id');
  check(root?.component === 'VoiceReply', 'VoiceReply component');
  check(root?.label === '声谈 · DSH', 'label');
  check(typeof root?.meta === 'string' && root.meta.startsWith('DSH · ') && root.meta.length > 'DSH · '.length, 'meta DSH provider/model');
  check(root?.tone === 'calm', 'tone calm');
  check(root?.text === envelope?.speak, 'component text equals speak');
  check(root?.duration === '0:00', 'duration 0:00');
  check(root?.playing === false, 'playing false');
  check(root?.playLabel === '重播', 'playLabel 重播');
  check(root?.playAction?.event?.name === 'replay_reply', 'replay_reply action');
  check(envelope?.speak !== prompt, 'reply is not the prompt echoed by a test double');
  check(choice?.message?.content === JSON.stringify(envelope), 'content is compact JSON without surrounding text');
  return { ok: failures.length === 0, failures, envelope };
}

function validateError(response, expectedStatus, expectedCode) {
  const failures = [];
  const check = (condition, label) => { if (!condition) failures.push(label); };
  check(response.status === expectedStatus, `HTTP ${expectedStatus} (got ${response.status})`);
  check(response.headers['content-type'] === 'application/json; charset=utf-8', 'error content-type JSON');
  check(typeof response.json?.error?.message === 'string' && response.json.error.message.length > 0, 'error.message');
  check(typeof response.json?.error?.type === 'string' && response.json.error.type.length > 0, 'error.type');
  check(typeof response.json?.error?.code === 'string' && response.json.error.code.length > 0, 'error.code');
  if (expectedCode !== undefined) check(response.json?.error?.code === expectedCode, `error.code ${expectedCode}`);
  check(!('choices' in (response.json ?? {})), 'no completion choices on error');
  return { ok: failures.length === 0, failures };
}

const report = {
  schema: 'dsh-shengtan-a2ui-bridge/smoke-evidence/1',
  testedAt: new Date().toISOString(),
  bridgeBaseUrl: base,
  mode: live ? 'live DSH Host plugin with real configured model' : 'protocol checks only',
  sanitization: 'No authorization headers, environment variables or credentials are recorded. Requests contain only harmless test prompts.',
  checks: {},
};

// --- discovery -------------------------------------------------------------
const health = await call('GET', '/health');
report.health = health;
const healthOk = health.status === 200
  && health.json?.status === 'ok'
  && health.json?.protocol === 'a2ui/1'
  && health.json?.plugin === 'dsh-shengtan-a2ui-bridge'
  && typeof health.json?.version === 'string'
  && typeof health.json?.model?.provider === 'string'
  && typeof health.json?.model?.model === 'string'
  && Object.keys(health.json ?? {}).sort().join(',') === 'model,plugin,protocol,status,version';
report.checks.health = { ok: healthOk, failures: healthOk ? [] : ['unexpected health status or fields'] };

const models = await call('GET', '/v1/models');
report.models = models;
const modelIds = Array.isArray(models.json?.data) ? models.json.data.map((m) => m.id) : [];
const modelsOk = models.status === 200 && models.json?.object === 'list' && modelIds.includes('dsh-a2ui')
  && models.json.data.every((m) => m.object === 'model' && typeof m.id === 'string' && typeof m.owned_by === 'string');
report.checks.models = { ok: modelsOk, modelIds, failures: modelsOk ? [] : ['model list contract'] };

// --- malformed and invalid requests (must not crash the Host) --------------
const malformed = await call('POST', '/v1/chat/completions', {
  rawBody: '{"model":"dsh-a2ui","messages":[{"role":"user","content":"unterminated',
  headers: { 'Content-Type': 'application/json; charset=utf-8' },
});
report.malformedJson = malformed;
report.checks.malformedJson = validateError(malformed, 400, 'invalid_json');

const validationCases = [
  ['missingMessages', { model: 'dsh-a2ui' }, 400, 'invalid_messages'],
  ['missingUserMessage', { model: 'dsh-a2ui', messages: [{ role: 'system', content: 'x' }] }, 400, 'missing_user_message'],
  ['emptyPrompt', { model: 'dsh-a2ui', messages: [{ role: 'user', content: [{ type: 'text', text: '  \n ' }] }] }, 400, 'empty_user_message'],
  ['nonTextPart', { model: 'dsh-a2ui', messages: [{ role: 'user', content: [{ type: 'image_url', image_url: { url: 'https://example.invalid/a.png' } }] }] }, 400, 'unsupported_content_part'],
  ['streamingRequested', { model: 'dsh-a2ui', stream: true, messages: [{ role: 'user', content: 'hello' }] }, 400, 'streaming_not_supported'],
];
report.validation = {};
for (const [name, body, status, code] of validationCases) {
  const response = await call('POST', '/v1/chat/completions', { jsonBody: body });
  report.validation[name] = { response, ...validateError(response, status, code) };
}

const wrongMethod = await call('GET', '/v1/chat/completions');
report.wrongMethod = { response: wrongMethod, ...validateError(wrongMethod, 405, 'method_not_allowed') };
const unknownRoute = await call('GET', '/not-a-bridge-route');
report.unknownRoute = { response: unknownRoute, ...validateError(unknownRoute, 404, 'not_found') };

const healthAfterErrors = await call('GET', '/health');
report.healthAfterErrors = healthAfterErrors;
report.checks.hostStillHealthyAfterMalformedRequests = {
  ok: healthAfterErrors.status === 200 && healthAfterErrors.json?.status === 'ok',
  failures: healthAfterErrors.status === 200 ? [] : ['health failed after malformed requests'],
};

if (live) {
  // --- primary real model request ------------------------------------------
  const primary = await call('POST', '/v1/chat/completions', {
    jsonBody: { model: 'dsh-a2ui', messages: [{ role: 'user', content: PRIMARY }] },
  });
  report.primary = {
    prompt: PRIMARY,
    response: primary,
    validation: validateCompletion(primary, PRIMARY),
  };
  if (primary.json) {
    report.primary.sessionId = primary.headers['x-dsh-session-id'];
    report.primary.realReply = report.primary.validation.envelope?.speak;
    report.primary.responseModel = primary.json.model;
    report.primary.meta = report.primary.validation.envelope?.messages?.[0]?.createSurface?.components?.[0]?.meta;
    report.primary.usage = primary.json.usage ?? null;
  }

  // --- two concurrent requests: isolated sessions and distinct real replies -
  const [arithmetic, english] = await Promise.all([
    call('POST', '/v1/chat/completions', {
      jsonBody: { model: 'dsh-a2ui', messages: [{ role: 'user', content: ARITHMETIC }] },
    }),
    call('POST', '/v1/chat/completions', {
      jsonBody: {
        model: 'dsh-a2ui',
        messages: [
          { role: 'system', content: 'This earlier system message is intentionally not forwarded by the bridge.' },
          { role: 'assistant', content: 'Earlier assistant text is intentionally not forwarded.' },
          { role: 'user', content: [{ type: 'text', text: ENGLISH }] },
        ],
      },
    }),
  ]);
  report.concurrent = {
    arithmetic: { prompt: ARITHMETIC, response: arithmetic, validation: validateCompletion(arithmetic, ARITHMETIC) },
    englishTextParts: { prompt: ENGLISH, response: english, validation: validateCompletion(english, ENGLISH) },
  };

  const ids = [report.primary.sessionId, arithmetic.headers['x-dsh-session-id'], english.headers['x-dsh-session-id']];
  const surfaces = [report.primary, report.concurrent.arithmetic, report.concurrent.englishTextParts]
    .map((x) => x.validation.envelope?.messages?.[0]?.createSurface?.surfaceId);
  const replies = [report.primary.realReply, report.concurrent.arithmetic.validation.envelope?.speak, report.concurrent.englishTextParts.validation.envelope?.speak];
  const concurrentOk = report.concurrent.arithmetic.validation.ok
    && report.concurrent.englishTextParts.validation.ok
    && new Set(ids).size === 3
    && new Set(surfaces).size === 3
    && new Set(replies).size === 3;
  report.checks.concurrentIsolation = {
    ok: concurrentOk,
    sessionIds: ids,
    surfaceIds: surfaces,
    uniqueSessionIds: new Set(ids).size === 3,
    uniqueSurfaceIds: new Set(surfaces).size === 3,
    distinctRealReplies: new Set(replies).size === 3,
    failures: concurrentOk ? [] : ['concurrent uniqueness or validation failed'],
  };
  report.checks.primary = report.primary.validation;
  report.checks.primaryNonCanned = {
    ok: Boolean(report.primary.realReply)
      && report.primary.realReply !== PRIMARY
      && report.primary.realReply !== report.concurrent.arithmetic.validation.envelope?.speak
      && report.primary.realReply !== report.concurrent.englishTextParts.validation.envelope?.speak
      && report.primary.validation.ok,
    failures: [],
  };
  report.summary = {
    primaryReply: report.primary.realReply,
    primarySessionId: report.primary.sessionId,
    primaryModel: report.primary.responseModel,
    primaryMeta: report.primary.meta,
    arithmeticReply: report.concurrent.arithmetic.validation.envelope?.speak,
    arithmeticSessionId: report.concurrent.arithmetic.response.headers['x-dsh-session-id'],
    englishReply: report.concurrent.englishTextParts.validation.envelope?.speak,
    englishSessionId: report.concurrent.englishTextParts.response.headers['x-dsh-session-id'],
  };
}

const extra = report.validation ? Object.entries(report.validation).map(([name, x]) => [name, x.ok]) : [];
report.allPassed = report.checks.health.ok
  && report.checks.models.ok
  && report.checks.malformedJson.ok
  && extra.every(([, ok]) => ok)
  && report.wrongMethod.ok
  && report.unknownRoute.ok
  && report.checks.hostStillHealthyAfterMalformedRequests.ok
  && (!live || (report.checks.primary.ok && report.checks.concurrentIsolation.ok && report.checks.primaryNonCanned.ok));

const outDir = path.join(pluginDir, 'test-evidence');
await mkdir(outDir, { recursive: true });
const outFile = path.join(outDir, live ? 'bridge-smoke.json' : 'bridge-protocol-negative.json');
await writeFile(outFile, JSON.stringify(report, null, 2) + '\n', 'utf8');
console.log(JSON.stringify({ outFile, allPassed: report.allPassed, summary: report.summary ?? null,
  failed: Object.entries(report.checks).filter(([, x]) => !x.ok).map(([k]) => k),
  validationFailed: Object.entries(report.validation).filter(([, x]) => !x.ok).map(([k]) => k) }, null, 2));
if (!report.allPassed) process.exitCode = 1;
