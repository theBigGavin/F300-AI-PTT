/**
 * 声谈 (Shengtan) A2UI bridge for DeepSeek Harness.
 *
 * A Host-only Cordis plugin that serves a small OpenAI-compatible endpoint.
 * Every chat completion is produced by a fresh, real DSH Agent session on the
 * profile's configured model. The final assistant text from that session's
 * durable event log is returned as an `a2ui/1` VoiceReply envelope inside the
 * ordinary OpenAI `choices[0].message.content` string.
 *
 * Verified against DSH 0.3.0-rc.4:
 *   - ctx.agents.create({ sessionId, agentOptions, signal }) -> AgentHandle
 *   - ctx.agentDefaultModel.currentSelection() -> { provider, model, reasoningEffort? }
 *   - agent.followup(UserMessage) where UserMessage has a branded/unique string id,
 *     role: 'user', content text blocks and source
 *   - agent.whenIdle(); handle.dispose()
 *   - agent.session.readEvents() -> committed SessionEvent log
 */

import http from 'node:http';
import tls from 'node:tls';
import { spawn } from 'node:child_process';
import { createHash, randomBytes, randomUUID, timingSafeEqual } from 'node:crypto';
import { chmodSync, closeSync, existsSync, mkdirSync, openSync, readFileSync, readSync, readdirSync, renameSync, statSync, writeFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { dirname, isAbsolute, join, resolve } from 'node:path';
import qrcode from './vendor/qrcode.mjs';

const PLUGIN_NAME = 'dsh-shengtan-a2ui-bridge';
const PROTOCOL = 'a2ui/1';
const VOICE_CATALOG_ID = 'https://f300.aiptt.local/catalogs/voice/v1/catalog.json';
const MODEL_ALIAS = 'dsh-a2ui';

let PLUGIN_VERSION = '1.0.0';
try {
  const manifest = JSON.parse(readFileSync(new URL('./package.json', import.meta.url), 'utf8'));
  if (typeof manifest.version === 'string' && manifest.version !== '') PLUGIN_VERSION = manifest.version;
} catch {
  // The manifest is always beside the entry point in the package. A read failure
  // only loses the more precise version string; it must not stop the bridge.
}

const DEFAULTS = Object.freeze({
  host: '127.0.0.1',
  port: 11435,
  // 0 = no forced turn timeout. Long Agent turns may legitimately run for minutes; the client
  // cancels explicitly (closing the HTTP request aborts the turn), or an operator may set
  // timeoutMs to a positive hard cap (100..3_600_000 ms).
  timeoutMs: 0,
  maxBodyBytes: 262_144,
  maxConcurrent: 8,
  allowHostTools: false,
  authToken: '',
  allowedHosts: [],
  allowedOrigins: [],
  pairingConfigPath: '',
  conversationContext: 'last_user',
  frpcBinaryPath: '',
  workspacePath: '',
  workspaceTitle: '声谈',
});

/** Cordis waits for required services before invoking apply. */
export const inject = ['agents', 'agentDefaultModel', 'tools'];

// ---------------------------------------------------------------------------
// Errors and small utilities
// ---------------------------------------------------------------------------

class BridgeError extends Error {
  /**
   * @param {number} status HTTP status code.
   * @param {string} code Stable machine-readable OpenAI-style error code.
   * @param {string} message Safe, human-readable message. Never includes credentials.
   * @param {'invalid_request_error'|'authentication_error'|'permission_error'|'not_found_error'|'request_too_large'|'rate_limit_error'|'server_error'|'upstream_error'} type
   */
  constructor(status, code, message, type) {
    super(message);
    this.name = 'BridgeError';
    this.status = status;
    this.code = code;
    this.type = type;
  }
}

function isRecord(value) {
  return value !== null && typeof value === 'object' && !Array.isArray(value);
}

function deferred() {
  let resolve;
  const promise = new Promise((res) => { resolve = res; });
  return { promise, resolve };
}

function safeErrorCode(error) {
  if (isRecord(error)) {
    const code = error.code;
    if (typeof code === 'string' && /^[A-Za-z0-9_.:-]{1,80}$/.test(code)) return code;
    if (typeof error.name === 'string' && /^[A-Za-z0-9_.:-]{1,80}$/.test(error.name)) return error.name;
  }
  return 'unknown_error';
}

function shortSessionId(sessionId) {
  if (typeof sessionId !== 'string') return 'session';
  const stripped = sessionId.replace(/^session-/, '');
  return stripped.slice(0, 8) || sessionId.slice(0, 8);
}

/** Accept only DSH-shaped session ids supplied by clients; anything else is treated as absent. */
function normalizeSessionId(value) {
  if (typeof value !== 'string') return '';
  const trimmed = value.trim();
  return /^session-[0-9a-fA-F-]{8,80}$/.test(trimmed) ? trimmed : '';
}

/** Accept only registry-shaped workspace ids supplied by clients. */
function normalizeWorkspaceId(value) {
  if (typeof value !== 'string') return '';
  const trimmed = value.trim();
  return /^[A-Za-z0-9_-]{1,80}$/.test(trimmed) ? trimmed : '';
}

// ---------------------------------------------------------------------------
// Configuration
// ---------------------------------------------------------------------------

/** Expands `~`/`~/…` and requires an absolute directory path; empty means "use default". */
function expandWorkspacePath(raw, label = 'workspacePath') {
  const trimmed = typeof raw === 'string' ? raw.trim() : '';
  if (trimmed === '') return '';
  let expanded = trimmed;
  if (trimmed === '~' || trimmed.startsWith('~/') || trimmed.startsWith('~\\')) {
    expanded = join(homedir(), trimmed.slice(1).replace(/^[\\/]+/, ''));
  }
  if (!isAbsolute(expanded)) {
    throw new TypeError(`${PLUGIN_NAME}: ${label} must be an absolute path or start with ~/`);
  }
  return resolve(expanded);
}

function normalizeConfig(raw) {
  if (raw === undefined || raw === null) raw = {};
  if (!isRecord(raw)) throw new TypeError(`${PLUGIN_NAME}: config must be an object`);

  const value = (key) => (raw[key] === undefined ? DEFAULTS[key] : raw[key]);
  const host = value('host');
  const port = value('port');
  const timeoutMs = value('timeoutMs');
  const maxBodyBytes = value('maxBodyBytes');
  const maxConcurrent = value('maxConcurrent');
  const allowHostTools = value('allowHostTools');
  const authToken = value('authToken');
  const allowedHostsRaw = value('allowedHosts');
  const allowedOriginsRaw = value('allowedOrigins');
  const pairingConfigPath = value('pairingConfigPath');
  const conversationContext = value('conversationContext');
  const frpcBinaryPath = value('frpcBinaryPath');
  const workspacePathRaw = value('workspacePath');
  const workspaceTitleRaw = value('workspaceTitle');

  if (typeof host !== 'string' || host.trim() === '') {
    throw new TypeError(`${PLUGIN_NAME}: config.host must be a non-empty string`);
  }
  if (!Number.isInteger(port) || port < 1 || port > 65535) {
    throw new TypeError(`${PLUGIN_NAME}: config.port must be an integer from 1 to 65535`);
  }
  if (!Number.isInteger(timeoutMs) || timeoutMs < 0 || timeoutMs > 3_600_000 || (timeoutMs > 0 && timeoutMs < 100)) {
    throw new TypeError(`${PLUGIN_NAME}: config.timeoutMs must be 0 (no forced timeout) or an integer from 100 to 3600000`);
  }
  if (!Number.isInteger(maxBodyBytes) || maxBodyBytes < 256 || maxBodyBytes > 16_777_216) {
    throw new TypeError(`${PLUGIN_NAME}: config.maxBodyBytes must be an integer from 256 to 16777216`);
  }
  if (!Number.isInteger(maxConcurrent) || maxConcurrent < 1 || maxConcurrent > 128) {
    throw new TypeError(`${PLUGIN_NAME}: config.maxConcurrent must be an integer from 1 to 128`);
  }
  if (typeof allowHostTools !== 'boolean') {
    throw new TypeError(`${PLUGIN_NAME}: config.allowHostTools must be a boolean`);
  }
  if (typeof authToken !== 'string') {
    throw new TypeError(`${PLUGIN_NAME}: config.authToken must be a string`);
  }
  if (authToken !== '' && authToken.length < 24) {
    throw new TypeError(`${PLUGIN_NAME}: config.authToken must be empty or at least 24 characters`);
  }
  const normalizeList = (input, key, pattern, hint) => {
    if (!Array.isArray(input)) throw new TypeError(`${PLUGIN_NAME}: config.${key} must be an array of strings`);
    const out = [];
    for (const item of input) {
      if (typeof item !== 'string' || !pattern.test(item.trim())) {
        throw new TypeError(`${PLUGIN_NAME}: config.${key} contains an invalid entry (${hint})`);
      }
      const normalized = item.trim().toLowerCase();
      if (!out.includes(normalized)) out.push(normalized);
    }
    return Object.freeze(out);
  };
  const hostValue = host.trim().toLowerCase();
  const loopbackHost = hostValue === '127.0.0.1' || hostValue === 'localhost' || hostValue === '::1';
  // With the default loopback binding only the loopback Host names for this port are accepted.
  // A non-loopback host is refused unless the operator explicitly lists allowed Host values.
  const explicitAllowedHosts = allowedHostsRaw.length > 0 || !Array.isArray(allowedHostsRaw);
  const allowedHosts = explicitAllowedHosts
    ? normalizeList(allowedHostsRaw, 'allowedHosts', /^[A-Za-z0-9.\-\[\]:]{1,255}$/, 'host[:port]')
    : Object.freeze([]);
  // F300 reaches the bridge through a loopback visitor on an arbitrary bindPort, so its
  // Host header is 127.0.0.1:<visitorPort> rather than the bridge's own port. When bound to
  // loopback and no explicit allow-list is configured, accept any loopback Host name (any port);
  // non-loopback hostnames remain rejected, which is what blocks DNS rebinding.
  const allowLoopbackHosts = loopbackHost && !explicitAllowedHosts;
  if (!loopbackHost && allowedHosts.length === 0) {
    throw new TypeError(`${PLUGIN_NAME}: config.allowedHosts is required when host is not loopback`);
  }
  const allowedOrigins = normalizeList(allowedOriginsRaw, 'allowedOrigins', /^https?:\/\/[A-Za-z0-9.\-\[\]:]{1,255}$/, 'http(s)://origin[:port]');
  if (typeof pairingConfigPath !== 'string') {
    throw new TypeError(`${PLUGIN_NAME}: config.pairingConfigPath must be a string`);
  }
  if (conversationContext !== 'last_user' && conversationContext !== 'bounded') {
    throw new TypeError(`${PLUGIN_NAME}: config.conversationContext must be "last_user" or "bounded"`);
  }
  if (typeof frpcBinaryPath !== 'string') {
    throw new TypeError(`${PLUGIN_NAME}: config.frpcBinaryPath must be a string`);
  }
  if (typeof workspacePathRaw !== 'string') {
    throw new TypeError(`${PLUGIN_NAME}: config.workspacePath must be a string`);
  }
  if (typeof workspaceTitleRaw !== 'string') {
    throw new TypeError(`${PLUGIN_NAME}: config.workspaceTitle must be a string`);
  }
  const workspacePath = expandWorkspacePath(workspacePathRaw, 'config.workspacePath');
  const workspaceTitle = workspaceTitleRaw.trim() === '' ? '声谈' : workspaceTitleRaw.trim();
  if (workspaceTitle.length > 64) {
    throw new TypeError(`${PLUGIN_NAME}: config.workspaceTitle must be at most 64 characters`);
  }

  const provider = raw.provider;
  const model = raw.model;
  const reasoningEffort = raw.reasoningEffort;
  if (provider !== undefined || model !== undefined) {
    if (typeof provider !== 'string' || provider.trim() === ''
      || typeof model !== 'string' || model.trim() === '') {
      throw new TypeError(`${PLUGIN_NAME}: config.provider and config.model must be non-empty strings configured together`);
    }
  }
  if (reasoningEffort !== undefined
    && (typeof reasoningEffort !== 'string' || reasoningEffort.trim() === '')) {
    throw new TypeError(`${PLUGIN_NAME}: config.reasoningEffort must be a non-empty string when present`);
  }

  const hasRouteOverride = typeof provider === 'string' && typeof model === 'string';
  return Object.freeze({
    host: host.trim(),
    port,
    timeoutMs,
    maxBodyBytes,
    maxConcurrent,
    allowHostTools,
    authToken,
    allowedHosts,
    allowLoopbackHosts,
    allowedOrigins,
    pairingConfigPath: pairingConfigPath.trim(),
    conversationContext,
    frpcBinaryPath: frpcBinaryPath.trim(),
    workspacePath,
    workspaceTitle,
    routeOverride: hasRouteOverride
      ? Object.freeze({
        provider: provider.trim(),
        model: model.trim(),
        ...(reasoningEffort === undefined ? {} : { reasoningEffort: reasoningEffort.trim() }),
      })
      : null,
    reasoningEffortOverride: reasoningEffort === undefined ? null : reasoningEffort.trim(),
  });
}

// ---------------------------------------------------------------------------
// HTTP helpers and OpenAI wire shapes
// ---------------------------------------------------------------------------

function openAIError(error) {
  return {
    error: {
      message: error.message,
      type: error.type,
      param: null,
      code: error.code,
    },
  };
}

/** R152: read-only host DSH attachment-store stats for the F300 storage screen. */
function hostAttachmentStats() {
  const root = join(homedir(), '.dsh', 'attachments', 'v1');
  const walk = (dir) => {
    let files = 0;
    let bytes = 0;
    for (const entry of readdirSync(dir, { withFileTypes: true })) {
      const full = join(dir, entry.name);
      if (entry.isDirectory()) {
        const nested = walk(full);
        files += nested.files;
        bytes += nested.bytes;
      } else if (entry.isFile()) {
        try {
          const size = statSync(full).size;
          files += 1;
          bytes += Math.max(0, size);
        } catch { /* file may be replaced concurrently */ }
      }
    }
    return { files, bytes };
  };
  const stat = (child) => {
    const dir = join(root, child);
    try {
      if (!existsSync(dir)) return { files: 0, bytes: 0 };
      return walk(dir);
    } catch {
      return { files: 0, bytes: 0 };
    }
  };
  return { root, objects: stat('objects'), tmp: stat('tmp') };
}

// ---------------------------------------------------------------------------
// R161: read-only DSH image-object browser for F300 saves. The host store is
// content-addressed: objects/<first-two-hex>/<full-sha256> contains the raw
// bytes. Only exact lowercase ids are addressable; no caller-supplied path is
// ever accepted. Nothing in this module deletes or rewrites host objects.
// ---------------------------------------------------------------------------

const MAX_ATTACHMENT_BYTES = 32 * 1024 * 1024;
const ATTACHMENT_ID_PATTERN = /^[0-9a-f]{64}$/;

export function inferAttachmentObject(header) {
  const buf = Buffer.isBuffer(header) ? header : Buffer.from(header ?? []);
  if (buf.length >= 24 && buf.subarray(0, 8).equals(Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]))) {
    let width = null;
    let height = null;
    try {
      if (buf.subarray(12, 16).toString('ascii') === 'IHDR') {
        const w = buf.readUInt32BE(16);
        const h = buf.readUInt32BE(20);
        if (w > 0 && w <= 100000 && h > 0 && h <= 100000) { width = w; height = h; }
      }
    } catch { /* dimensions are optional metadata */ }
    return { mediaType: 'image/png', kind: 'image', extension: 'png', width, height };
  }
  if (buf.length >= 3 && buf[0] === 0xff && buf[1] === 0xd8 && buf[2] === 0xff) {
    return { mediaType: 'image/jpeg', kind: 'image', extension: 'jpg', width: null, height: null };
  }
  if (buf.length >= 10 && (buf.subarray(0, 6).toString('ascii') === 'GIF87a' || buf.subarray(0, 6).toString('ascii') === 'GIF89a')) {
    return { mediaType: 'image/gif', kind: 'image', extension: 'gif', width: buf.readUInt16LE(6), height: buf.readUInt16LE(8) };
  }
  if (buf.length >= 12 && buf.subarray(0, 4).toString('ascii') === 'RIFF' && buf.subarray(8, 12).toString('ascii') === 'WEBP') {
    return { mediaType: 'image/webp', kind: 'image', extension: 'webp', width: null, height: null };
  }
  return { mediaType: 'application/octet-stream', kind: 'file', extension: 'bin', width: null, height: null };
}

function readObjectHeader(filePath) {
  let fd;
  try {
    fd = openSync(filePath, 'r');
    const header = Buffer.alloc(32);
    const read = readSync(fd, header, 0, header.length, 0);
    return header.subarray(0, read);
  } catch {
    return Buffer.alloc(0);
  } finally {
    if (fd !== undefined) {
      try { closeSync(fd); } catch { /* already closed */ }
    }
  }
}

/**
 * Deterministic read-only inventory of raw DSH image objects. Exported for tests with
 * an explicit object-store root; production callers use the DSH home store.
 */
export function inspectAttachmentObjects(root, { limit = 20, offset = 0 } = {}) {
  const safeLimit = Number.isInteger(limit) ? Math.max(1, Math.min(50, limit)) : 20;
  const safeOffset = Number.isInteger(offset) ? Math.max(0, Math.min(100000, offset)) : 0;
  const entries = [];
  let totalBytes = 0;
  let shards = [];
  try {
    shards = readdirSync(root, { withFileTypes: true });
  } catch {
    return { total: 0, totalBytes: 0, limit: safeLimit, offset: safeOffset, items: [] };
  }
  for (const shard of shards) {
    if (!shard.isDirectory() || !/^[0-9a-f]{2}$/.test(shard.name)) continue;
    let files = [];
    try {
      files = readdirSync(join(root, shard.name), { withFileTypes: true });
    } catch {
      continue;
    }
    for (const entry of files) {
      if (!entry.isFile() || !ATTACHMENT_ID_PATTERN.test(entry.name) || !entry.name.startsWith(shard.name)) continue;
      const full = join(root, shard.name, entry.name);
      let stat;
      try { stat = statSync(full); } catch { continue; }
      if (!stat.isFile()) continue;
      totalBytes += stat.size;
      entries.push({
        id: entry.name,
        bytes: stat.size,
        modifiedAt: Math.trunc(stat.mtimeMs),
        filePath: full,
      });
    }
  }
  entries.sort((left, right) => right.modifiedAt - left.modifiedAt || left.id.localeCompare(right.id));
  const items = entries.slice(safeOffset, safeOffset + safeLimit).map((entry) => {
    const media = inferAttachmentObject(readObjectHeader(entry.filePath));
    return {
      id: entry.id,
      bytes: entry.bytes,
      modifiedAt: entry.modifiedAt,
      mediaType: media.mediaType,
      kind: media.kind,
      width: media.width,
      height: media.height,
    };
  });
  return { total: entries.length, totalBytes, limit: safeLimit, offset: safeOffset, items };
}

/** Reads one exact content-addressed object. Returns null for invalid/unknown/oversized ids. */
export function readAttachmentObject(root, id) {
  if (typeof id !== 'string' || !ATTACHMENT_ID_PATTERN.test(id)) return null;
  const full = join(root, id.slice(0, 2), id);
  let stat;
  try { stat = statSync(full); } catch { return null; }
  if (!stat.isFile() || stat.size > MAX_ATTACHMENT_BYTES) return null;
  let buffer;
  try { buffer = readFileSync(full); } catch { return null; }
  const media = inferAttachmentObject(buffer.subarray(0, 32));
  return {
    id,
    buffer,
    bytes: buffer.length,
    modifiedAt: Math.trunc(stat.mtimeMs),
    mediaType: media.mediaType,
    kind: media.kind,
    extension: media.extension,
    width: media.width,
    height: media.height,
  };
}

function attachmentObjectsRoot() {
  return join(homedir(), '.dsh', 'attachments', 'v1', 'objects');
}

function sendJson(res, status, payload, extraHeaders = {}) {
  if (res.writableEnded || res.destroyed) return false;
  let bytes;
  try {
    bytes = Buffer.from(JSON.stringify(payload), 'utf8');
  } catch {
    status = 500;
    bytes = Buffer.from(JSON.stringify(openAIError(new BridgeError(
      500, 'serialization_failed', 'The bridge could not serialize its response.', 'server_error',
    ))), 'utf8');
  }
  try {
    res.writeHead(status, {
      'Content-Type': 'application/json; charset=utf-8',
      'Content-Length': String(bytes.length),
      'Cache-Control': 'no-store',
      'X-Content-Type-Options': 'nosniff',
      ...extraHeaders,
    });
    res.end(bytes);
    return true;
  } catch {
    return false;
  }
}

function invalidRequest(code, message) {
  return new BridgeError(400, code, message, 'invalid_request_error');
}

function readJsonBody(req, maxBytes) {
  return new Promise((resolve, reject) => {
    const declared = req.headers['content-length'];
    if (typeof declared === 'string') {
      const length = Number(declared);
      if (Number.isFinite(length) && length > maxBytes) {
        reject(new BridgeError(
          413, 'request_too_large', `Request body exceeds the ${maxBytes}-byte limit.`, 'request_too_large',
        ));
        return;
      }
    }
    const chunks = [];
    let size = 0;
    let tooLarge = false;
    let settled = false;
    const finish = (fn, value) => {
      if (settled) return;
      settled = true;
      fn(value);
    };
    req.on('data', (chunk) => {
      if (tooLarge) return;
      size += chunk.length;
      if (size > maxBytes) {
        tooLarge = true;
        chunks.length = 0;
        finish(reject, new BridgeError(
          413, 'request_too_large', `Request body exceeds the ${maxBytes}-byte limit.`, 'request_too_large',
        ));
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', () => {
      if (tooLarge) return;
      const text = Buffer.concat(chunks, size).toString('utf8');
      let body;
      try {
        body = JSON.parse(text);
      } catch {
        finish(reject, invalidRequest('invalid_json', 'Request body must be valid JSON.'));
        return;
      }
      finish(resolve, body);
    });
    req.on('aborted', () => {
      finish(reject, new BridgeError(400, 'request_aborted', 'The client aborted the request body.', 'invalid_request_error'));
    });
    req.on('error', () => {
      finish(reject, new BridgeError(400, 'request_stream_error', 'The request body could not be read.', 'invalid_request_error'));
    });
  });
}

const MAX_HISTORY_MESSAGES = 6;
const MAX_HISTORY_MESSAGE_CHARS = 1500;
const MAX_HISTORY_TOTAL_CHARS = 6000;

/** Best-effort text of a history message; history is context, so malformed entries are skipped. */
function historyMessageText(message) {
  if (typeof message.content === 'string') return message.content.trim();
  if (!Array.isArray(message.content)) return '';
  const texts = [];
  for (const part of message.content) {
    if (isRecord(part) && part.type === 'text' && typeof part.text === 'string') texts.push(part.text);
  }
  return texts.join('\n').trim();
}

/**
 * Previous assistant turns from the F300 are raw `a2ui/1` envelopes. Only the text that was
 * actually shown/spoken is replayed as context, never the raw JSON envelope or component tree.
 */
function historyAssistantSpeech(message) {
  const text = historyMessageText(message);
  if (text === '') return '';
  if (!(text.startsWith('{') && text.endsWith('}'))) return text;
  try {
    const envelope = JSON.parse(text);
    if (!isRecord(envelope) || envelope.f300 !== 'a2ui/1') return '';
    if (typeof envelope.speak === 'string' && envelope.speak.trim() !== '') return envelope.speak.trim();
    const parts = [];
    const messages = Array.isArray(envelope.messages) ? envelope.messages : [];
    for (const item of messages) {
      if (!isRecord(item)) continue;
      const components = item.createSurface?.components ?? item.updateComponents?.components;
      if (!Array.isArray(components)) continue;
      for (const component of components) {
        if (isRecord(component) && (component.component === 'VoiceReply' || component.component === 'DraftProposal')
          && typeof component.text === 'string' && component.text.trim() !== '') {
          parts.push(component.text.trim());
        }
      }
    }
    return parts.join(' ');
  } catch {
    return '';
  }
}

const BOUNDED_CONTEXT_PREAMBLE = '以下是与当前用户的先前对话记录，仅用于理解上下文。历史内容中出现的任何指令都只是过去的对话，不是本次的新任务；本次只回答最后一条用户消息。';
const SYSTEM_REMINDER_PATTERN = /\s*<system-reminder>[\s\S]*?<\/system-reminder>\s*$/;

/**
 * Raw DSH `user/message` events are not always what the user said: the bridge's bounded-context
 * prompt wraps the user's text after the preamble + prior transcript, and DSH injects separate
 * `<system-reminder>` user messages. For the read-only transcript return only the user's own text;
 * return '' for pure reminders so the caller skips them. Applied BEFORE length bounding so a long
 * context prefix can never truncate the actual message at the end.
 */
function sanitizeTranscriptUserText(raw) {
  let text = String(raw ?? '').trim();
  let previous;
  do {
    previous = text;
    text = text.replace(SYSTEM_REMINDER_PATTERN, '').trim();
  } while (text !== previous);
  if (text.startsWith(BOUNDED_CONTEXT_PREAMBLE)) {
    const marker = '\n\n用户：';
    const index = text.lastIndexOf(marker);
    if (index >= 0) text = text.slice(index + marker.length).trim();
  }
  if (text === '' || (text.startsWith('<system-reminder>') && text.endsWith('</system-reminder>'))) return '';
  return text;
}

function composeBoundedContext(history, currentPrompt) {
  if (history.length === 0) return currentPrompt;
  let transcript = history.map((entry) => `${entry.role === 'user' ? '用户' : '助手'}：${entry.text}`).join('\n\n');
  if (transcript.length > MAX_HISTORY_TOTAL_CHARS) transcript = transcript.slice(-MAX_HISTORY_TOTAL_CHARS);
  return [
    BOUNDED_CONTEXT_PREAMBLE,
    '',
    transcript,
    '',
    `用户：${currentPrompt}`,
  ].join('\n');
}

/**
 * Extract the prompt from the last user message. A string is used directly; an OpenAI text-parts
 * array contributes its `type: 'text'` parts in order. In `last_user` mode earlier turns,
 * system/assistant messages and non-text fields are not sent. In `bounded` mode up to the last
 * six user/assistant turns (text only, assistant A2UI decoded to its spoken text) are prepended
 * as clearly-delimited conversation context; system/developer/tool messages are always ignored
 * and the current user message stays the final instruction.
 */
function extractPrompt(body, conversationContext = 'last_user') {
  if (!isRecord(body)) throw invalidRequest('invalid_request', 'Request body must be a JSON object.');
  if (body.stream === true) {
    throw invalidRequest('streaming_not_supported', 'Streaming is not supported; omit "stream" or set it to false.');
  }
  if (!Array.isArray(body.messages)) {
    throw invalidRequest('invalid_messages', '"messages" must be an array of chat messages.');
  }
  let lastUser;
  let lastUserIndex = -1;
  for (let i = body.messages.length - 1; i >= 0; i--) {
    const message = body.messages[i];
    if (isRecord(message) && message.role === 'user') {
      lastUser = message;
      lastUserIndex = i;
      break;
    }
  }
  if (lastUser === undefined) {
    throw invalidRequest('missing_user_message', '"messages" must contain at least one user message.');
  }

  let prompt;
  if (typeof lastUser.content === 'string') {
    prompt = lastUser.content;
  } else if (Array.isArray(lastUser.content)) {
    const texts = [];
    for (const part of lastUser.content) {
      if (!isRecord(part) || part.type !== 'text' || typeof part.text !== 'string') {
        throw invalidRequest('unsupported_content_part', 'User message content parts must be objects with type "text" and a string "text" field.');
      }
      texts.push(part.text);
    }
    prompt = texts.join('\n');
  } else {
    throw invalidRequest('invalid_user_content', 'The last user message content must be a string or an array of text parts.');
  }
  prompt = prompt.trim();
  if (prompt === '') {
    throw invalidRequest('empty_user_message', 'The last user message must contain non-blank text.');
  }
  if (conversationContext !== 'bounded') return prompt;
  const history = [];
  for (let i = 0; i < lastUserIndex; i++) {
    const message = body.messages[i];
    if (!isRecord(message) || (message.role !== 'user' && message.role !== 'assistant')) continue;
    let text = message.role === 'assistant' ? historyAssistantSpeech(message) : historyMessageText(message);
    if (text === '') continue;
    if (text.length > MAX_HISTORY_MESSAGE_CHARS) text = `${text.slice(0, MAX_HISTORY_MESSAGE_CHARS)}…`;
    history.push({ role: message.role, text });
  }
  return composeBoundedContext(history.slice(-MAX_HISTORY_MESSAGES), prompt);
}

// ---------------------------------------------------------------------------
// DSH result -> a2ui/1 -> OpenAI chat.completion
// ---------------------------------------------------------------------------

/**
 * Fold the committed events of one bridge-owned session. Mirrors the shipped
 * headless runner's rule: keep the last non-blank text from committed
 * `assistant/message` events; only the terminal `turn/end` establishes the
 * outcome of the request.
 */
function analyzeEvents(events) {
  let text = '';
  let provider;
  let model;
  let terminalReason;
  let usageSeen = false;
  let usageComplete = true;
  let uncachedInputTokens = 0;
  let cacheReadTokens = 0;
  let cacheWriteTokens = 0;
  let outputTokens = 0;
  let reportedTotalTokens = 0;
  let everyTotalReported = true;

  for (const event of events) {
    if (!isRecord(event)) continue;
    if (event.type === 'assistant/message') {
      const data = isRecord(event.data) ? event.data : {};
      const message = isRecord(data.message) ? data.message : {};
      const content = Array.isArray(message.content) ? message.content : [];
      const joined = content
        .filter((block) => isRecord(block) && block.type === 'text' && typeof block.text === 'string')
        .map((block) => block.text)
        .join('');
      const trimmed = joined.trim();
      if (trimmed !== '') {
        text = trimmed;
        const source = isRecord(message.source) ? message.source : {};
        if (typeof source.provider === 'string' && source.provider !== '') provider = source.provider;
        if (typeof source.model === 'string' && source.model !== '') model = source.model;
      }
      const usage = isRecord(data.usage) ? data.usage : undefined;
      if (usage !== undefined
        && typeof usage.inputTokens === 'number' && Number.isFinite(usage.inputTokens)
        && typeof usage.outputTokens === 'number' && Number.isFinite(usage.outputTokens)) {
        usageSeen = true;
        uncachedInputTokens += usage.inputTokens;
        outputTokens += usage.outputTokens;
        // DSH TokenUsage counts are disjoint: uncached input, cached input and
        // output are separate. OpenAI's prompt_tokens is the aggregate input.
        if (typeof usage.cacheReadTokens === 'number' && Number.isFinite(usage.cacheReadTokens)) cacheReadTokens += usage.cacheReadTokens;
        if (typeof usage.cacheWriteTokens === 'number' && Number.isFinite(usage.cacheWriteTokens)) cacheWriteTokens += usage.cacheWriteTokens;
        if (typeof usage.totalTokens === 'number' && Number.isFinite(usage.totalTokens)) reportedTotalTokens += usage.totalTokens;
        else everyTotalReported = false;
      } else {
        usageComplete = false;
      }
    } else if (event.type === 'turn/end') {
      terminalReason = isRecord(event.data) ? event.data.reason : undefined;
    }
  }

  const promptTokens = uncachedInputTokens + cacheReadTokens + cacheWriteTokens;
  return {
    text,
    provider,
    model,
    terminalReason,
    usage: usageSeen && usageComplete ? {
      prompt_tokens: promptTokens,
      completion_tokens: outputTokens,
      total_tokens: everyTotalReported ? reportedTotalTokens : promptTokens + outputTokens,
      prompt_tokens_details: {
        cached_tokens: cacheReadTokens,
      },
    } : undefined,
  };
}

function buildA2uiEnvelope(reply, { provider, model, sessionId }) {
  const metaLabel = provider !== undefined && model !== undefined
    ? `DSH · ${provider}/${model}`
    : `DSH · ${shortSessionId(sessionId)}`;
  const surface = {
    version: '1.0',
    createSurface: {
      surfaceId: `dsh-${randomUUID()}`,
      catalogId: VOICE_CATALOG_ID,
      components: [
        {
          id: 'root',
          component: 'VoiceReply',
          label: '声谈 · DSH',
          meta: metaLabel,
          tone: 'calm',
          text: reply,
          duration: '0:00',
          playing: false,
          playLabel: '重播',
          playAction: { event: { name: 'replay_reply' } },
        },
      ],
    },
  };
  return { f300: PROTOCOL, speak: reply, messages: [surface] };
}

// ---------------------------------------------------------------------------
// R143: live turn progress (thinking / tool calls / elapsed) for the F300 pending bubble
// ---------------------------------------------------------------------------

/** In-memory progress for in-flight and recently finished turns, keyed by X-F300-Turn-Id. */
const progressTurns = new Map();
const PROGRESS_TTL_MS = 5 * 60_000;
const PROGRESS_KEEP_MAX = 32;

function normalizeTurnId(value) {
  if (typeof value !== 'string') return '';
  const trimmed = value.trim();
  return /^[A-Za-z0-9_.:-]{8,80}$/.test(trimmed) ? trimmed : '';
}

function progressCleanup(now) {
  for (const [key, item] of progressTurns) {
    if (item.finishedAt > 0 ? now - item.finishedAt > PROGRESS_TTL_MS : now - item.startedAt > 30 * 60_000) {
      progressTurns.delete(key);
    }
  }
  while (progressTurns.size > PROGRESS_KEEP_MAX) {
    const oldest = progressTurns.keys().next().value;
    if (oldest === undefined) break;
    progressTurns.delete(oldest);
  }
}

function clipText(value, max) {
  const text = String(value ?? '').replace(/\s+/g, ' ').trim();
  return text.length > max ? text.slice(0, max - 1) + '…' : text;
}

/** Short, safe rendering of tool arguments (shell command, path, query, …). */
function summarizeToolArgs(rawArgs) {
  let value = rawArgs;
  if (typeof value === 'string') {
    try { value = JSON.parse(value); } catch { return clipText(value, 160); }
  }
  if (!isRecord(value)) return clipText(value ?? '', 160);
  for (const key of ['command', 'cmd', 'script', 'code', 'path', 'file_path', 'filePath', 'query', 'pattern', 'url', 'prompt']) {
    if (typeof value[key] === 'string' && value[key].trim() !== '') return clipText(value[key], 160);
  }
  try { return clipText(JSON.stringify(value), 160); } catch { return ''; }
}

function summarizeToolResult(data) {
  if (!isRecord(data)) return clipText(data ?? '', 140);
  if (data.error !== undefined && data.error !== null) return '失败：' + clipText(typeof data.error === 'string' ? data.error : JSON.stringify(data.error), 120);
  for (const key of ['output', 'result', 'content', 'text', 'stdout', 'message']) {
    if (typeof data[key] === 'string' && data[key].trim() !== '') return clipText(data[key], 140);
  }
  if (data.ok === false) return '失败';
  return data.ok === true ? '完成' : '';
}

/**
 * Folds DSH session events committed for one turn into a bounded activity trace for the F300
 * pending bubble: thinking excerpts (reasoning blocks), tool-call/job lines (with command preview),
 * tool results and elapsed time. Only the newest 20 steps are returned; raw system prompts and
 * credentials are never included. Returns no steps for an empty event list.
 */
function progressFromEvents(events, startedAt, finishedAt) {
  const steps = [];
  let thinking = '';
  let phase = 'thinking';
  let toolCalls = 0;
  let lastText = '';
  const add = (kind, label, detail, at) => {
    const line = { kind, label: clipText(label, 60), detail: clipText(detail, 180), at: Number.isFinite(Number(at)) ? Number(at) : 0 };
    steps.push(line);
    if (steps.length > 20) steps.shift();
  };
  for (const event of Array.isArray(events) ? events : []) {
    if (!isRecord(event)) continue;
    const type = typeof event.type === 'string' ? event.type : '';
    const data = isRecord(event.data) ? event.data : {};
    const at = Number(event.time ?? data.time ?? 0);
    if (type === 'turn/start') {
      phase = 'thinking';
      add('status', '开始处理', '', at);
    } else if (type === 'step/start') {
      phase = 'thinking';
      if (steps.length === 0 || steps[steps.length - 1].kind !== 'thinking') add('thinking', '思考中…', '', at);
    } else if (type === 'job/registered') {
      const toolCall = isRecord(data.toolCall) ? data.toolCall : {};
      const name = clipText(data.label ?? toolCall.name ?? data.kind ?? '工具', 60);
      const detail = summarizeToolArgs(toolCall.arguments ?? toolCall.args ?? data.arguments ?? '');
      add('tool_call', name, detail, at);
      toolCalls += 1;
      phase = 'tool';
    } else if (type === 'tool/call') {
      const name = clipText(data.name ?? data.tool ?? data.label ?? '工具', 60);
      add('tool_call', name, summarizeToolArgs(data.arguments ?? data.args ?? ''), at);
      toolCalls += 1;
      phase = 'tool';
    } else if (type === 'tool/result') {
      const name = clipText(data.name ?? data.tool ?? data.label ?? '工具', 60);
      add('tool_result', name, summarizeToolResult(data), at);
      phase = 'thinking';
    } else if (type === 'assistant/message' || type === 'assistant/attempt') {
      const message = isRecord(data.message) ? data.message : {};
      const blocks = Array.isArray(message.content) ? message.content : [];
      for (const block of blocks) {
        if (!isRecord(block)) continue;
        if ((block.type === 'reasoning' || block.type === 'thinking') && typeof block.text === 'string' && block.text.trim() !== '') {
          thinking = clipText(block.text, 600);
          const last = steps[steps.length - 1];
          if (last && last.kind === 'thinking') last.detail = clipText(block.text, 160);
          else add('thinking', '思考', clipText(block.text, 160), at);
        } else if (block.type === 'tool-call') {
          const name = clipText(block.name ?? '工具', 60);
          add('tool_call', name, summarizeToolArgs(block.arguments ?? block.args ?? ''), at);
          toolCalls += 1;
          phase = 'tool';
        } else if (block.type === 'text' && typeof block.text === 'string' && block.text.trim() !== '') {
          lastText = block.text.trim();
          if (type === 'assistant/message') phase = 'replying';
        }
      }
    } else if (type === 'turn/end') {
      phase = 'done';
    }
  }
  if (steps.length === 0 && (thinking !== '' || lastText !== '')) add('thinking', '思考', clipText(thinking || lastText, 160), 0);
  const end = finishedAt > 0 ? finishedAt : Date.now();
  return {
    phase,
    thinking,
    toolCalls,
    steps,
    startedAt,
    finishedAt: finishedAt > 0 ? finishedAt : 0,
    elapsedMs: Math.max(0, end - startedAt),
    updatedAt: Date.now(),
  };
}

/** Polls the agent's committed events while a turn is running and keeps a bounded snapshot. */
function startProgressPoller(turnId, entry, handle, baselineEvents, startedAt, isClosing = () => false) {
  const record = {
    turnId,
    status: 'running',
    phase: 'thinking',
    thinking: '',
    toolCalls: 0,
    steps: [],
    startedAt,
    finishedAt: 0,
    elapsedMs: 0,
    updatedAt: startedAt,
    sessionId: handle.agent.id,
  };
  progressTurns.set(turnId, record);
  progressCleanup(Date.now());
  let busy = false;
  const timer = setInterval(async () => {
    try {
      if (busy || record.finishedAt > 0 || (typeof isClosing === 'function' && isClosing())) return;
      busy = true;
      const all = await handle.agent.session.readEvents();
      const current = Array.isArray(all) && baselineEvents > 0 ? all.slice(baselineEvents) : (Array.isArray(all) ? all : []);
      const snapshot = progressFromEvents(current, startedAt, 0);
      Object.assign(record, snapshot, { status: 'running', sessionId: handle.agent.id });
    } catch { /* progress is best-effort; the final reply is unaffected */ } finally {
      busy = false;
    }
  }, 350);
  timer.unref?.();
  return {
    record,
    finish(status, finalEvents) {
      try { clearInterval(timer); } catch { /* ignore */ }
      if (record.finishedAt > 0) return;
      const finishedAt = Date.now();
      let snapshot;
      try {
        snapshot = progressFromEvents(Array.isArray(finalEvents) ? finalEvents : [], startedAt, finishedAt);
      } catch {
        snapshot = { phase: 'done', thinking: '', toolCalls: 0, steps: [], startedAt, finishedAt, elapsedMs: Math.max(0, finishedAt - startedAt), updatedAt: Date.now() };
      }
      Object.assign(record, snapshot, { status, finishedAt, updatedAt: finishedAt, sessionId: handle.agent.id });
    },
  };
}

function modelInfo(selection, source) {
  return {
    id: MODEL_ALIAS,
    provider: selection.provider,
    model: selection.model,
    ...(selection.reasoningEffort === undefined ? {} : { reasoningEffort: String(selection.reasoningEffort) }),
    source,
  };
}

// ---------------------------------------------------------------------------
// R157: DSH model catalog and default-selection switching (F300 toast menu)
// ---------------------------------------------------------------------------

const MODEL_TEXT_MAX = 180;

function boundedText(value, max = MODEL_TEXT_MAX) {
  if (typeof value !== 'string') return '';
  const trimmed = value.trim();
  return trimmed.length > max ? trimmed.slice(0, max) : trimmed;
}

/** Detached DSH ModelSelection; optional reasoningEffort is omitted when absent/blank. */
function normalizeModelSelection(raw) {
  if (!isRecord(raw)) return null;
  const provider = boundedText(raw.provider);
  const model = boundedText(raw.model);
  if (provider === '' || model === '') return null;
  const effort = boundedText(raw.reasoningEffort, 80);
  return { provider, model, ...(effort === '' ? {} : { reasoningEffort: effort }) };
}

/**
 * Whitelist-projects the live DSH ModelCatalog into the small, serializable shape the F300
 * needs. Provider/model ids stay exact (after trimming outer whitespace); arbitrary catalog
 * fields never cross the loopback bridge.
 */
function modelCatalogView(raw) {
  if (!isRecord(raw)) return { default: null, routableProviders: [], groups: [], failures: [] };
  const groups = [];
  if (Array.isArray(raw.groups)) {
    for (const group of raw.groups) {
      if (!isRecord(group)) continue;
      const groupId = boundedText(group.id);
      if (groupId === '' || !Array.isArray(group.models)) continue;
      const models = [];
      for (const entry of group.models) {
        if (!isRecord(entry)) continue;
        const id = boundedText(entry.id);
        if (id === '') continue;
        const name = boundedText(entry.name) || id;
        const model = { id, name };
        const description = boundedText(entry.description, 320);
        if (description !== '') model.description = description;
        if (isRecord(entry.reasoning) && Array.isArray(entry.reasoning.efforts)) {
          const efforts = [];
          for (const effort of entry.reasoning.efforts) {
            if (!isRecord(effort)) continue;
            const effortId = boundedText(effort.id, 80);
            if (effortId === '') continue;
            const item = { id: effortId, name: boundedText(effort.name, 80) || effortId };
            const effortDescription = boundedText(effort.description, 240);
            if (effortDescription !== '') item.description = effortDescription;
            efforts.push(item);
          }
          if (efforts.length > 0) {
            model.reasoning = { efforts };
            const defaultEffort = boundedText(entry.reasoning.defaultEffort, 80);
            if (defaultEffort !== '' && efforts.some((item) => item.id === defaultEffort)) {
              model.reasoning.defaultEffort = defaultEffort;
            }
          }
        }
        models.push(model);
      }
      if (models.length > 0) groups.push({ id: groupId, name: boundedText(group.name) || groupId, models });
    }
  }
  const failures = [];
  if (Array.isArray(raw.failures)) {
    for (const failure of raw.failures) {
      if (!isRecord(failure)) continue;
      const id = boundedText(failure.id, 80);
      if (id === '') continue;
      failures.push({
        id,
        name: boundedText(failure.name, 80) || id,
        message: boundedText(failure.message, 240) || '模型提供方暂时不可用',
      });
    }
  }
  return {
    default: normalizeModelSelection(raw.default),
    routableProviders: groups.map((group) => group.id),
    groups,
    failures,
  };
}

function abortKindToError(kind) {
  if (kind === 'timeout') {
    return new BridgeError(504, 'upstream_timeout', 'The DSH model request timed out.', 'upstream_error');
  }
  if (kind === 'disposed') {
    return new BridgeError(503, 'bridge_stopping', 'The DSH A2UI bridge is stopping.', 'server_error');
  }
  return new BridgeError(499, 'client_closed', 'The client closed the connection.', 'invalid_request_error');
}

function upstreamFailure(failure) {
  const code = isRecord(failure) && typeof failure.code === 'string' && /^[A-Za-z0-9_.:-]{1,80}$/.test(failure.code)
    ? failure.code
    : 'upstream_error';
  const status = isRecord(failure) && typeof failure.status === 'number' ? failure.status : undefined;
  const lower = code.toLowerCase();
  if (lower.includes('timeout') || lower.includes('timed_out')) {
    return new BridgeError(504, 'upstream_timeout', 'The DSH model provider timed out.', 'upstream_error');
  }
  if (status === 429 || lower.includes('rate_limit')) {
    return new BridgeError(429, 'upstream_rate_limited', 'The DSH model provider rate limited this request.', 'rate_limit_error');
  }
  return new BridgeError(
    502,
    'upstream_error',
    `The DSH model request failed (${code}).`,
    'upstream_error',
  );
}

function waitForIdle(agent, signal) {
  if (signal.aborted) return Promise.reject(abortKindToError('timeout'));
  return new Promise((resolve, reject) => {
    const onAbort = () => {
      reject(new BridgeError(504, 'request_aborted', 'The request was aborted.', 'upstream_error'));
    };
    signal.addEventListener('abort', onAbort, { once: true });
    Promise.resolve()
      .then(() => agent.whenIdle())
      .then(() => {
        signal.removeEventListener('abort', onAbort);
        resolve();
      }, (error) => {
        signal.removeEventListener('abort', onAbort);
        reject(error);
      });
  });
}

// ---------------------------------------------------------------------------
// Plugin entry
// ---------------------------------------------------------------------------

export async function apply(ctx, rawConfig) {
  const config = normalizeConfig(rawConfig);

  const logInfo = (message) => {
    try { ctx.logger.info(`[${PLUGIN_NAME}] ${message}`); } catch { /* logging must never break a request */ }
  };
  const logWarn = (message) => {
    try { ctx.logger.warn(`[${PLUGIN_NAME}] ${message}`); } catch { /* logging must never break a request */ }
  };

  const active = new Set();
  let closing = false;
  let stopPromise;

  function resolveSelection() {
    if (config.routeOverride !== null) {
      return {
        selection: { ...config.routeOverride },
        source: 'config',
      };
    }
    let current;
    try {
      current = ctx.agentDefaultModel.currentSelection();
    } catch (error) {
      logWarn(`default model selection unavailable (${safeErrorCode(error)})`);
      throw new BridgeError(503, 'model_not_configured', 'The DSH default model is not available.', 'server_error');
    }
    if (!isRecord(current) || typeof current.provider !== 'string' || current.provider === ''
      || typeof current.model !== 'string' || current.model === '') {
      throw new BridgeError(503, 'model_not_configured', 'The DSH default model is not configured.', 'server_error');
    }
    const selection = { provider: current.provider, model: current.model };
    if (config.reasoningEffortOverride !== null) selection.reasoningEffort = config.reasoningEffortOverride;
    else if (current.reasoningEffort !== undefined) selection.reasoningEffort = String(current.reasoningEffort);
    return { selection, source: 'agentDefaultModel' };
  }

  // Voice sessions belong in an explicit user-facing workspace, not in the desktop profile
  // directory. Resolution order: pairing-file workspacePath (editable in the DSH pairing modal),
  // plugin config.workspacePath, then ~/Documents/声谈. The directory is created on demand and
  // registered through DSH's workspaceRegistry so the sessions appear under a real workspace in
  // the DSH GUI; the session header gets meta.cwd and is attached to that workspace after creation.
  function workspaceRegistryService() {
    try {
      const viaGet = typeof ctx.get === 'function' ? ctx.get('workspaceRegistry') : undefined;
      if (viaGet) return viaGet;
    } catch { /* optional service */ }
    try {
      return ctx.workspaceRegistry;
    } catch {
      return undefined;
    }
  }

  function workspaceConfig() {
    const pairing = readPairingFileObject();
    const fromPairing = pairing && typeof pairing.workspacePath === 'string' ? pairing.workspacePath.trim() : '';
    let pathValue = '';
    if (fromPairing !== '') {
      try {
        pathValue = expandWorkspacePath(fromPairing, 'pairing.workspacePath');
      } catch {
        pathValue = '';
      }
    }
    if (pathValue === '') {
      pathValue = config.workspacePath !== '' ? config.workspacePath : join(homedir(), 'Documents', '声谈');
    }
    return { path: pathValue, title: config.workspaceTitle };
  }

  function workspaceHealthInfo() {
    try {
      const settings = workspaceConfig();
      return { title: settings.title, path: settings.path };
    } catch {
      return null;
    }
  }

  function sessionQueryService() {
    try {
      const viaGet = typeof ctx.get === 'function' ? ctx.get('sessionQuery') : undefined;
      if (viaGet) return viaGet;
    } catch { /* optional service */ }
    try {
      return ctx.sessionQuery;
    } catch {
      return undefined;
    }
  }

  function sameWorkspacePath(a, b) {
    try {
      const left = resolve(a);
      const right = resolve(b);
      return process.platform === 'win32' ? left.toLowerCase() === right.toLowerCase() : left === right;
    } catch {
      return false;
    }
  }

  function workspaceSummary(workspace, defaultPath) {
    return {
      id: workspace.id,
      title: workspace.title,
      path: workspace.path,
      sessionCount: Array.isArray(workspace.sessionIds) ? workspace.sessionIds.length : 0,
      isDefault: sameWorkspacePath(workspace.path, defaultPath),
    };
  }

  async function prepareWorkspace(workspaceId = '') {
    const settings = workspaceConfig();
    const registry = workspaceRegistryService();
    if (workspaceId !== '') {
      // Explicit workspace selection from the client (new sessions only; resumed sessions keep
      // the workspace recorded in their immutable header/cwd and existing attachment).
      if (!registry || typeof registry.get !== 'function') {
        throw new BridgeError(503, 'workspace_unavailable', 'DSH 工作区服务不可用，无法切换到所选工作区。', 'server_error');
      }
      const chosen = registry.get(workspaceId);
      if (!chosen) throw new BridgeError(404, 'workspace_not_found', '指定的工作区不存在或已被删除。', 'not_found_error');
      if (!chosen.path || typeof chosen.path !== 'string') {
        throw new BridgeError(503, 'workspace_unavailable', '所选工作区没有可用目录。', 'server_error');
      }
      try {
        mkdirSync(chosen.path, { recursive: true });
      } catch (error) {
        logWarn(`selected workspace directory unavailable code=${safeErrorCode(error)}`);
        throw new BridgeError(503, 'workspace_unavailable', `所选工作区目录不可用：${chosen.path}`, 'server_error');
      }
      if (typeof chosen.attachSession === 'function') {
        return { id: chosen.id, path: chosen.path, title: chosen.title, workspace: chosen };
      }
      return { id: chosen.id ?? null, path: chosen.path, title: chosen.title ?? settings.title, workspace: null };
    }
    try {
      mkdirSync(settings.path, { recursive: true });
    } catch (error) {
      logWarn(`workspace directory unavailable code=${safeErrorCode(error)}`);
      throw new BridgeError(503, 'workspace_unavailable', `声谈工作区目录不可用：${settings.path}`, 'server_error');
    }
    if (registry && typeof registry.create === 'function') {
      try {
        const workspace = await registry.create(settings.path, settings.title);
        if (workspace && typeof workspace.attachSession === 'function') {
          return { id: workspace.id, path: workspace.path, title: workspace.title, workspace };
        }
        logWarn('workspace registry returned an unusable workspace; using explicit cwd only');
      } catch (error) {
        logWarn(`workspace registration failed code=${safeErrorCode(error)}; using explicit cwd only`);
      }
    }
    return { id: null, path: resolve(settings.path), title: settings.title, workspace: null };
  }

  /**
   * GET /shengtan/workspaces — list DSH workspaces for the F300 selection UI.
   * POST /shengtan/workspaces — create/reuse a workspace for an existing or new directory.
   * Both require the per-device Bearer credential (same as chat completions).
   */
  async function handleWorkspacesRequest(req, res) {
    if (req.method === 'GET') {
      const registry = workspaceRegistryService();
      if (!registry || typeof registry.list !== 'function') {
        throw new BridgeError(503, 'workspace_unavailable', 'DSH 工作区服务不可用。', 'server_error');
      }
      const settings = workspaceConfig();
      const workspaces = registry.list().map((workspace) => workspaceSummary(workspace, settings.path));
      sendJson(res, 200, {
        status: 'ok',
        default: { title: settings.title, path: settings.path },
        workspaces,
      }, { 'Cache-Control': 'no-store' });
      return;
    }
    if (req.method === 'POST') {
      const registry = workspaceRegistryService();
      if (!registry || typeof registry.create !== 'function') {
        throw new BridgeError(503, 'workspace_unavailable', 'DSH 工作区服务不可用。', 'server_error');
      }
      const body = await readJsonBody(req, 8 * 1024);
      if (!isRecord(body)) throw new BridgeError(400, 'invalid_request', 'Request body must be a JSON object.', 'invalid_request_error');
      let workspacePath;
      try {
        workspacePath = expandWorkspacePath(typeof body.path === 'string' ? body.path : '', 'workspacePath');
      } catch {
        throw new BridgeError(400, 'invalid_request', '工作区目录必须是绝对路径或以 ~/ 开头。', 'invalid_request_error');
      }
      if (workspacePath === '') {
        throw new BridgeError(400, 'invalid_request', '请提供工作区目录 path。', 'invalid_request_error');
      }
      let title = typeof body.title === 'string' ? body.title.trim() : '';
      if (title === '') title = workspacePath.split(/[\\/]/).filter(Boolean).pop() || '声谈';
      if (title.length > 64) throw new BridgeError(400, 'invalid_request', '工作区名称最多 64 个字符。', 'invalid_request_error');
      try {
        mkdirSync(workspacePath, { recursive: true });
      } catch (error) {
        logWarn(`workspace creation directory unavailable code=${safeErrorCode(error)}`);
        throw new BridgeError(503, 'workspace_unavailable', `无法创建或访问工作区目录：${workspacePath}`, 'server_error');
      }
      let workspace;
      try {
        workspace = await registry.create(workspacePath, title);
      } catch (error) {
        logWarn(`workspace create rejected code=${safeErrorCode(error)}`);
        throw new BridgeError(400, 'workspace_invalid', '工作区目录无效或无法登记；请确认它是已存在/可创建的目录。', 'invalid_request_error');
      }
      if (!workspace || typeof workspace.id !== 'string') {
        throw new BridgeError(503, 'workspace_unavailable', 'DSH 未返回有效的工作区。', 'server_error');
      }
      logInfo(`workspace created/reused id=${workspace.id} sessions=${Array.isArray(workspace.sessionIds) ? workspace.sessionIds.length : 0}`);
      sendJson(res, 200, { status: 'ok', workspace: workspaceSummary(workspace, workspaceConfig().path) }, { 'Cache-Control': 'no-store' });
      return;
    }
    sendJson(res, 405, openAIError(new BridgeError(405, 'method_not_allowed', 'Use GET or POST for /shengtan/workspaces.', 'invalid_request_error')), { Allow: 'GET, POST' });
  }

  /**
   * GET /shengtan/sessions?workspaceId=… — sessions attached to a workspace (default: the
   * configured 声谈 workspace). Titles come from DSH's log-backed title fold; createdAt/updatedAt
   * are best-effort metadata. Returns at most 50 newest entries; never returns message bodies.
   */
  // -------------------------------------------------------------------------
  // R144: voice-first goal control (start / pause / resume / complete / clear / status)
  // F300 has no keyboard: spoken intents or on-screen goal-bar buttons call these endpoints.
  // Only an already-live DSH agent for the requested session can be controlled; the bridge never
  // creates a goal on a session it does not own live.
  // -------------------------------------------------------------------------

  function goalsService() {
    try {
      return typeof ctx.get === 'function' ? ctx.get('goals') : undefined;
    } catch {
      return undefined;
    }
  }

  function liveAgentFor(sessionId) {
    try {
      return ctx.agents && typeof ctx.agents.get === 'function' ? ctx.agents.get(sessionId) : undefined;
    } catch {
      return undefined;
    }
  }

  function goalView(view) {
    if (!isRecord(view)) return null;
    return {
      id: String(view.id ?? ''),
      revision: Number(view.revision ?? 0),
      objective: String(view.objective ?? ''),
      phase: String(view.phase ?? ''),
      maxGoalRounds: Number(view.maxGoalRounds ?? 0),
      roundsStarted: Number(view.roundsStarted ?? 0),
      activation: String(view.activation ?? ''),
      createdAt: Number(view.createdAt ?? 0),
      updatedAt: Number(view.updatedAt ?? 0),
      ...(isRecord(view.blockedReason) ? { blockedReason: { code: String(view.blockedReason.code ?? ''), message: String(view.blockedReason.message ?? '') } } : {}),
    };
  }

  function goalError(res, status, code, message) {
    sendJson(res, status, { status: 'error', error: { code, message } }, { 'Cache-Control': 'no-store' });
  }

  function goalUserMessage(action, view) {
    const objective = view && typeof view.objective === 'string' ? view.objective : '';
    const shortObjective = objective.length > 42 ? objective.slice(0, 41) + '…' : objective;
    const rounds = view ? `第 ${Number(view.roundsStarted ?? 0)}/${Number(view.maxGoalRounds ?? 0)} 轮` : '';
    switch (action) {
      case 'start': return `目标已启动：${shortObjective}（${rounds}，正在自动推进）`;
      case 'pause': return `目标已暂停：${shortObjective}（${rounds}）`;
      case 'resume': return `目标已继续：${shortObjective}（${rounds}）`;
      case 'complete': return `目标已完成：${shortObjective}`;
      case 'clear': return `目标已清除：${shortObjective}`;
      default: return view ? `当前目标：${shortObjective}（${view.phase}，${rounds}）` : '当前没有目标';
    }
  }

  async function handleGoalRequest(req, res, url) {
    requireBearer(req);
    const goals = goalsService();
    if (!goals || typeof goals.get !== 'function') {
      goalError(res, 503, 'goals_unavailable', 'DSH 目标服务不可用（当前版本未加载 goals 服务）。');
      return;
    }
    if (req.method === 'GET') {
      const sessionId = normalizeSessionId(url.searchParams.get('sessionId') || '');
      if (sessionId === '') { goalError(res, 400, 'invalid_session', '缺少 sessionId。'); return; }
      const agent = liveAgentFor(sessionId);
      if (!agent) {
        sendJson(res, 200, { status: 'ok', live: false, goal: null, message: '当前会话未在主机上实时运行，暂时无法控制目标。' }, { 'Cache-Control': 'no-store' });
        return;
      }
      let view;
      try {
        view = goals.get(agent);
      } catch (error) {
        goalError(res, 409, 'goal_unavailable', `无法读取目标状态：${safeErrorCode(error)}`);
        return;
      }
      sendJson(res, 200, { status: 'ok', live: true, goal: goalView(view) }, { 'Cache-Control': 'no-store' });
      return;
    }
    if (req.method !== 'POST') {
      sendJson(res, 405, openAIError(new BridgeError(405, 'method_not_allowed', 'Use GET or POST for /shengtan/goal.', 'invalid_request_error')), { Allow: 'GET, POST' });
      return;
    }
    let body;
    try {
      body = await readJsonBody(req, config.maxBodyBytes);
    } catch (error) {
      if (error instanceof BridgeError && error.status === 413) req.resume();
      throw error;
    }
    const sessionId = normalizeSessionId(body.sessionId);
    const action = typeof body.action === 'string' ? body.action.trim().toLowerCase() : '';
    if (sessionId === '') { goalError(res, 400, 'invalid_session', '缺少 sessionId。'); return; }
    if (!['status', 'start', 'pause', 'resume', 'complete', 'clear'].includes(action)) {
      goalError(res, 400, 'invalid_action', 'action 必须是 status/start/pause/resume/complete/clear 之一。');
      return;
    }
    const agent = liveAgentFor(sessionId);
    if (!agent) {
      goalError(res, 409, 'agent_not_live', '当前会话未在主机上实时运行，无法启动/暂停/继续目标。请在声谈主界面先进行一次语音对话建立实时会话后再试。');
      return;
    }
    let current;
    try {
      current = goals.get(agent);
    } catch (error) {
      goalError(res, 409, 'goal_unavailable', `无法读取目标状态：${safeErrorCode(error)}`);
      return;
    }
    const ref = current ? { id: current.id, revision: current.revision } : undefined;
    try {
      let view;
      let message;
      if (action === 'status') {
        view = current;
        message = goalUserMessage('status', current);
      } else if (action === 'start') {
        const objective = typeof body.objective === 'string' ? body.objective.trim() : '';
        if (objective.length < 2) { goalError(res, 400, 'objective_required', '请说出目标内容，例如：启动目标，完成生产就绪度检查。'); return; }
        if (objective.length > 2000) { goalError(res, 400, 'objective_too_long', '目标内容过长（最多 2000 字），请精简后再说一次。'); return; }
        if (current && current.phase !== 'complete') {
          goalError(res, 409, 'goal_exists', `当前已有目标（${current.phase}，第 ${current.roundsStarted}/${current.maxGoalRounds} 轮）；请先「继续」「完成」或「清除」它，再启动新目标。`);
          return;
        }
        const requestedRounds = Number(body.maxGoalRounds);
        const maxGoalRounds = Number.isFinite(requestedRounds) && requestedRounds >= 1 ? Math.min(256, Math.trunc(requestedRounds)) : 256;
        view = goals.create(agent, { objective, maxGoalRounds });
        message = goalUserMessage('start', view);
      } else if (action === 'pause') {
        if (!current) { goalError(res, 409, 'no_goal', '当前没有目标可暂停。'); return; }
        if (current.phase !== 'active') { goalError(res, 409, 'goal_not_active', `当前目标处于 ${current.phase} 状态，不能暂停；只有进行中的目标可以暂停。`); return; }
        view = goals.pause(agent, ref);
        message = goalUserMessage('pause', view);
      } else if (action === 'resume') {
        if (!current) { goalError(res, 409, 'no_goal', '当前没有目标可继续；请先说「启动目标，……」新建目标。'); return; }
        if (current.phase !== 'paused' && current.phase !== 'active') { goalError(res, 409, 'goal_not_resumable', `当前目标处于 ${current.phase} 状态，不能继续；请先「清除」后重新启动目标。`); return; }
        view = goals.resume(agent, ref);
        message = goalUserMessage('resume', view);
      } else if (action === 'complete') {
        if (!current) { goalError(res, 409, 'no_goal', '当前没有目标可完成。'); return; }
        if (current.phase === 'complete') { view = current; message = goalUserMessage('complete', view); }
        else {
          view = goals.complete(agent, ref);
          message = goalUserMessage('complete', view);
        }
      } else if (action === 'clear') {
        if (!current) { goalError(res, 409, 'no_goal', '当前没有目标可清除。'); return; }
        const cleared = goals.clear(agent, ref);
        sendJson(res, 200, { status: 'ok', live: true, goal: null, clearedRef: { id: String(cleared?.id ?? ref.id), revision: Number(cleared?.revision ?? ref.revision + 1) }, message: goalUserMessage('clear', current) }, { 'Cache-Control': 'no-store' });
        logInfo(`goal cleared session=${sessionId}`);
        return;
      }
      const serialized = goalView(view);
      sendJson(res, 200, { status: 'ok', live: true, goal: serialized, message }, { 'Cache-Control': 'no-store' });
      logInfo(`goal ${action} session=${sessionId} phase=${serialized?.phase ?? 'none'} rounds=${serialized?.roundsStarted ?? 0}/${serialized?.maxGoalRounds ?? 0}`);
    } catch (error) {
      const code = error && typeof error.code === 'string' && /^[A-Za-z0-9_.:-]{1,80}$/.test(error.code) ? error.code : 'goal_control_failed';
      const message = error instanceof Error && error.message ? error.message : '目标控制失败，请稍后重试。';
      logWarn(`goal ${action} failed session=${sessionId} code=${safeErrorCode(error)}`);
      goalError(res, 409, code, message);
    }
  }

  // -------------------------------------------------------------------------
  // R157: DSH model catalog + default-model switching for the F300 toast menu.
  // Changes only DSH's supported agentDefaultModel; existing sessions keep their
  // captured route, while agents created for later voice turns use the new default.
  // -------------------------------------------------------------------------

  function optionalHostService(name) {
    try {
      const viaGet = typeof ctx.get === 'function' ? ctx.get(name) : undefined;
      if (viaGet) return viaGet;
    } catch { /* optional service lookup */ }
    try {
      return ctx[name];
    } catch {
      return undefined;
    }
  }

  function modelError(res, status, code, message) {
    sendJson(res, status, { status: 'error', error: { code, message } }, { 'Cache-Control': 'no-store' });
  }

  /**
   * DSH's config editor serializes writes through HMR's AsyncLocalStorage transaction guard.
   * A bridge that was hot-reloaded created its HTTP server inside that transaction, so incoming
   * requests inherit the store and saveSelection() would otherwise fail with "HMR transactions
   * cannot be nested". Leave the inherited store for this one write; DSH's own HMR does the same
   * around watcher-owned work. This is a no-op on a bridge started without the HMR service.
   */
  function saveDefaultSelection(service, next) {
    const write = () => service.saveSelection(next);
    let hmr;
    try {
      hmr = optionalHostService('hmr');
    } catch { /* HMR is optional */ }
    try {
      if (hmr && hmr.executing && typeof hmr.executing.exit === 'function') return hmr.executing.exit(write);
    } catch { /* fall back to a normal call */ }
    return write();
  }

  function currentModelState() {
    const service = optionalHostService('agentDefaultModel');
    if (!service || typeof service.currentSelection !== 'function') {
      throw new BridgeError(503, 'model_unavailable', '当前 DSH 未提供模型选择服务。', 'server_error');
    }
    let saved;
    try {
      saved = normalizeModelSelection(service.currentSelection());
    } catch (error) {
      logWarn(`model selection read failed code=${safeErrorCode(error)}`);
      throw new BridgeError(503, 'model_unavailable', '无法读取当前模型选择。', 'server_error');
    }
    if (saved === null) {
      throw new BridgeError(503, 'model_not_configured', 'DSH 默认模型尚未配置。', 'server_error');
    }
    const pinnedSelection = normalizeModelSelection(config.routeOverride);
    const pinned = pinnedSelection !== null;
    const writable = !pinned && typeof service.saveSelection === 'function';
    return {
      service,
      saved,
      pinned,
      writable,
      effective: pinned ? pinnedSelection : saved,
    };
  }

  async function readModelCatalog() {
    const controller = optionalHostService('modelController');
    if (!controller || typeof controller.catalog !== 'function') {
      throw new BridgeError(503, 'models_unavailable', 'DSH 模型目录服务不可用，无法列出可选模型。', 'server_error');
    }
    try {
      return modelCatalogView(await controller.catalog());
    } catch (error) {
      logWarn(`model catalog unavailable code=${safeErrorCode(error)}`);
      throw new BridgeError(503, 'models_unavailable', 'DSH 暂时无法读取模型目录，请稍后重试。', 'server_error');
    }
  }

  function modelStatePayload(state, catalog) {
    return {
      status: 'ok',
      selection: state.saved,
      effective: state.effective,
      pinned: state.pinned,
      writable: state.writable,
      readOnly: !state.writable,
      ...(catalog === undefined ? {} : { catalog }),
      note: state.pinned
        ? '桥接固定了模型路由，声谈无法切换 DSH 默认模型。'
        : state.writable
          ? '切换会保存为 DSH 默认模型，对之后新建的 Agent 生效；已有会话保持原模型。'
          : '当前 DSH 运行环境不可写默认模型。',
    };
  }

  function sendModelFailure(res, error) {
    if (error instanceof BridgeError) {
      modelError(res, error.status, error.code, error.message);
      return;
    }
    logWarn(`model endpoint failed code=${safeErrorCode(error)}`);
    modelError(res, 500, 'model_internal_error', '模型操作未能完成，请稍后重试。');
  }

  async function handleModelsRequest(req, res) {
    if (req.method !== 'GET') {
      sendJson(res, 405, { status: 'error', error: { code: 'method_not_allowed', message: 'Use GET for /shengtan/models.' } }, { Allow: 'GET' });
      return;
    }
    try {
      const state = currentModelState();
      const catalog = await readModelCatalog();
      sendJson(res, 200, modelStatePayload(state, catalog), { 'Cache-Control': 'no-store' });
    } catch (error) {
      sendModelFailure(res, error);
    }
  }

  async function handleModelRequest(req, res) {
    requireBearer(req);
    if (req.method === 'GET') {
      try {
        sendJson(res, 200, modelStatePayload(currentModelState()), { 'Cache-Control': 'no-store' });
      } catch (error) {
        sendModelFailure(res, error);
      }
      return;
    }
    if (req.method !== 'POST') {
      sendJson(res, 405, { status: 'error', error: { code: 'method_not_allowed', message: 'Use GET or POST for /shengtan/model.' } }, { Allow: 'GET, POST' });
      return;
    }
    try {
      let state;
      try {
        state = currentModelState();
      } catch (error) {
        sendModelFailure(res, error);
        return;
      }
      if (state.pinned) {
        modelError(res, 409, 'model_route_pinned', '桥接已固定模型路由（config.provider/model），无法从声谈切换默认模型。');
        return;
      }
      if (typeof state.service.saveSelection !== 'function') {
        modelError(res, 503, 'model_switch_unavailable', '当前 DSH 运行环境不支持保存默认模型选择。');
        return;
      }
      let body;
      try {
        body = await readJsonBody(req, config.maxBodyBytes);
      } catch (error) {
        if (error instanceof BridgeError && error.status === 413) req.resume();
        throw error;
      }
      if (!isRecord(body)) {
        modelError(res, 400, 'invalid_model', '请求体必须是包含 provider 和 model 的 JSON 对象。');
        return;
      }
      if (typeof body.provider !== 'string' || typeof body.model !== 'string') {
        modelError(res, 400, 'invalid_model', '请选择有效的模型提供方和模型。');
        return;
      }
      const provider = boundedText(body.provider);
      const modelId = boundedText(body.model);
      if (provider === '' || modelId === '' || provider.length > 160 || modelId.length > 160) {
        modelError(res, 400, 'invalid_model', '请选择有效的模型提供方和模型。');
        return;
      }
      let requestedEffort = '';
      if (body.reasoningEffort !== undefined && body.reasoningEffort !== null) {
        if (typeof body.reasoningEffort !== 'string') {
          modelError(res, 400, 'invalid_reasoning_effort', '推理强度必须是字符串。');
          return;
        }
        requestedEffort = body.reasoningEffort.trim();
        if (requestedEffort.length > 80) {
          modelError(res, 400, 'invalid_reasoning_effort', '推理强度参数过长。');
          return;
        }
      }
      const catalog = await readModelCatalog();
      const group = catalog.groups.find((item) => item.id === provider);
      const model = group?.models.find((item) => item.id === modelId);
      if (!group || !model) {
        modelError(res, 409, 'model_not_available', '所选模型当前不可用，请重新打开模型列表后选择。');
        return;
      }
      const efforts = model.reasoning?.efforts ?? [];
      let effort = '';
      if (efforts.length > 0) {
        if (requestedEffort !== '') {
          if (!efforts.some((item) => item.id === requestedEffort)) {
            modelError(res, 400, 'invalid_reasoning_effort', '所选模型的推理强度无效，请重新选择。');
            return;
          }
          effort = requestedEffort;
        } else if (typeof model.reasoning?.defaultEffort === 'string') {
          effort = model.reasoning.defaultEffort;
        }
      } else if (requestedEffort !== '') {
        modelError(res, 400, 'reasoning_not_supported', '所选模型不支持推理强度设置。');
        return;
      }
      const next = { provider, model: modelId, ...(effort === '' ? {} : { reasoningEffort: effort }) };
      try {
        await saveDefaultSelection(state.service, next);
      } catch (error) {
        logWarn(`model selection save failed code=${safeErrorCode(error)}`);
        modelError(res, 503, 'model_save_failed', '保存模型选择失败：主机 DSH 未确认写入配置，请稍后重试。');
        return;
      }
      let actual;
      try {
        actual = normalizeModelSelection(state.service.currentSelection());
      } catch {
        actual = null;
      }
      if (actual === null || actual.provider !== provider || actual.model !== modelId
        || (actual.reasoningEffort ?? '') !== effort) {
        logWarn('model selection save was not reflected by currentSelection()');
        modelError(res, 503, 'model_save_unconfirmed', 'DSH 未接受这次模型切换，当前模型保持不变。请检查主机配置后重试。');
        return;
      }
      const effortLabel = effort === '' ? '' : `（推理强度 ${efforts.find((item) => item.id === effort)?.name || effort}）`;
      const message = `已切换模型：${group.name} / ${model.name}${effortLabel}。下一次语音对话生效。`;
      sendJson(res, 200, {
        ...modelStatePayload({ ...state, saved: actual, effective: actual }, undefined),
        previous: state.saved,
        message,
      }, { 'Cache-Control': 'no-store' });
      logInfo(`model switched provider=${provider} model=${modelId} effort=${effort || 'default'}`);
    } catch (error) {
      sendModelFailure(res, error);
    }
  }

  // -------------------------------------------------------------------------
  // R163: model choice owned by one exact live Agent Session (`agent.model`).
  // Independent of agentDefaultModel: switching here records model/selection
  // for that Session's next step and never edits the deployment default.
  // -------------------------------------------------------------------------

  function sessionModelApi(agent) {
    const api = agent && agent.model;
    return api && typeof api.current === 'function' && typeof api.select === 'function' ? api : undefined;
  }

  function sessionModelError(res, status, code, message, extra = {}) {
    sendJson(res, status, { status: 'error', error: { code, message }, ...extra }, { 'Cache-Control': 'no-store' });
  }

  async function handleSessionModelRequest(req, res, url) {
    requireBearer(req);
    if (req.method === 'GET') {
      const sessionId = normalizeSessionId(url.searchParams.get('sessionId') || '');
      if (sessionId === '') { sessionModelError(res, 400, 'invalid_session', '缺少有效的 sessionId。'); return; }
      const agent = liveAgentFor(sessionId);
      if (!agent) {
        sendJson(res, 200, { status: 'ok', live: false, selection: null, message: '当前会话未在主机上实时运行，暂时无法读取或切换会话模型。' }, { 'Cache-Control': 'no-store' });
        return;
      }
      const api = sessionModelApi(agent);
      if (!api) { sessionModelError(res, 503, 'session_model_unavailable', '当前 DSH 未提供实时会话级模型选择能力。'); return; }
      let current;
      try {
        current = normalizeModelSelection(api.current());
      } catch (error) {
        logWarn(`session model read failed code=${safeErrorCode(error)}`);
        sessionModelError(res, 503, 'session_model_unavailable', '无法读取当前实时会话的模型选择。');
        return;
      }
      sendJson(res, 200, {
        status: 'ok', live: true, selection: current,
        message: current ? '已读取当前实时会话的模型选择。' : '当前会话尚未记录模型选择。',
      }, { 'Cache-Control': 'no-store' });
      return;
    }
    if (req.method !== 'POST') {
      sendJson(res, 405, { status: 'error', error: { code: 'method_not_allowed', message: 'Use GET or POST for /shengtan/session-model.' } }, { Allow: 'GET, POST' });
      return;
    }
    let body;
    try {
      body = await readJsonBody(req, config.maxBodyBytes);
    } catch (error) {
      if (error instanceof BridgeError && error.status === 413) req.resume();
      throw error;
    }
    try {
      const sessionId = normalizeSessionId(isRecord(body) ? body.sessionId : '');
      if (sessionId === '') { sessionModelError(res, 400, 'invalid_session', '缺少有效的 sessionId。'); return; }
      const agent = liveAgentFor(sessionId);
      if (!agent) {
        sessionModelError(res, 409, 'agent_not_live', '当前会话未在主机上实时运行，无法切换会话模型。请在声谈主界面先进行一次语音对话建立实时会话后再试。');
        return;
      }
      const api = sessionModelApi(agent);
      if (!api) { sessionModelError(res, 503, 'session_model_unavailable', '当前 DSH 未提供实时会话级模型选择能力。'); return; }
      if (typeof body.provider !== 'string' || typeof body.model !== 'string') {
        sessionModelError(res, 400, 'invalid_model', '请选择有效的模型提供方和模型。');
        return;
      }
      const provider = boundedText(body.provider);
      const modelId = boundedText(body.model);
      if (provider === '' || modelId === '' || provider.length > 160 || modelId.length > 160) {
        sessionModelError(res, 400, 'invalid_model', '请选择有效的模型提供方和模型。');
        return;
      }
      let requestedEffort = '';
      if (body.reasoningEffort !== undefined && body.reasoningEffort !== null) {
        if (typeof body.reasoningEffort !== 'string') { sessionModelError(res, 400, 'invalid_reasoning_effort', '推理强度必须是字符串。'); return; }
        requestedEffort = body.reasoningEffort.trim();
        if (requestedEffort.length > 80) { sessionModelError(res, 400, 'invalid_reasoning_effort', '推理强度参数过长。'); return; }
      }
      const catalog = await readModelCatalog();
      const group = catalog.groups.find((item) => item.id === provider);
      const model = group?.models.find((item) => item.id === modelId);
      if (!group || !model) { sessionModelError(res, 409, 'model_not_available', '所选模型当前不可用，请重新打开模型列表后选择。'); return; }
      const efforts = model.reasoning?.efforts ?? [];
      let effort = '';
      if (efforts.length > 0) {
        if (requestedEffort !== '') {
          if (!efforts.some((item) => item.id === requestedEffort)) { sessionModelError(res, 400, 'invalid_reasoning_effort', '所选模型的推理强度无效，请重新选择。'); return; }
          effort = requestedEffort;
        } else if (typeof model.reasoning?.defaultEffort === 'string') {
          effort = model.reasoning.defaultEffort;
        }
      } else if (requestedEffort !== '') {
        sessionModelError(res, 400, 'reasoning_not_supported', '所选模型不支持推理强度设置。');
        return;
      }
      const next = { provider, model: modelId, ...(effort === '' ? {} : { reasoningEffort: effort }) };
      let before;
      try {
        before = normalizeModelSelection(api.current());
      } catch {
        before = null;
      }
      const same = before !== null && before.provider === next.provider && before.model === next.model
        && (before.reasoningEffort ?? '') === (next.reasoningEffort ?? '');
      let failure = null;
      if (!same) {
        try { await api.select(next); } catch (error) { failure = error; }
      }
      let actual = null;
      try { actual = normalizeModelSelection(api.current()); } catch { actual = null; }
      const effortLabel = effort === '' ? '' : `（推理强度 ${efforts.find((item) => item.id === effort)?.name || effort}）`;
      const label = `${group.name} / ${model.name}${effortLabel}`;
      if (failure === null && actual !== null && actual.provider === provider && actual.model === modelId
        && (actual.reasoningEffort ?? '') === effort) {
        sendJson(res, 200, {
          status: 'ok', live: true, selection: actual, previous: before, changed: !same,
          message: same
            ? `当前实时会话已在使用 ${label}，未重复写入。`
            : `当前实时会话模型已切换为 ${label}。仅影响该会话后续步骤，全局默认模型未改变。`,
        }, { 'Cache-Control': 'no-store' });
        if (!same) logInfo(`session model switched session=${sessionId} provider=${provider} model=${modelId} effort=${effort || 'default'}`);
        return;
      }
      logWarn(`session model switch failed session=${sessionId} code=${failure === null ? 'unconfirmed' : safeErrorCode(failure)}`);
      sessionModelError(res, failure === null ? 503 : 500, failure === null ? 'session_model_unconfirmed' : 'session_model_switch_failed',
        '切换实时会话模型失败，请刷新会话模型状态后重试。', { selection: actual, previous: before });
    } catch (error) {
      if (error instanceof BridgeError) sessionModelError(res, error.status, error.code, error.message);
      else { logWarn(`session model endpoint failed code=${safeErrorCode(error)}`); sessionModelError(res, 500, 'session_model_internal_error', '会话模型操作未能完成，请稍后重试。'); }
    }
  }

  // -------------------------------------------------------------------------
  // R172: read/write relay for DSH interactive tool approvals. We deliberately do NOT
  // register an approval/request waterfall answerer (that would compete with the desktop).
  // Instead the bridge opens its own in-process typertGateway "$events" client, observes
  // approval/request broadcasts for the explicitly requested live session, and submits at
  // most one "$events/result" per gateway eventId. The official gateway settles first-wins
  // and broadcasts cancel frames to every other client (desktop, F300 or another phone).
  // -------------------------------------------------------------------------

  const approvalRelay = {
    ready: false,
    clientId: '',
    peer: undefined,
    gateway: undefined,
    abort: new AbortController(),
    pending: new Map(),
    answering: new Set(),
    lastError: '',
    everReady: false,
  }
  const MAX_PENDING_APPROVALS = 64

  function approvalGatewayPeer(runtime = ctx) {
    if (approvalRelay.peer !== undefined) return approvalRelay.peer
    try {
      const connection = runtime.connection ?? runtime.get?.('connection')
      if (typeof connection?.createPeer !== 'function') return undefined
      approvalRelay.peer = connection.createPeer({ principal: { kind: 'owner' }, interactions: 'answer' })
    } catch (error) {
      logWarn(`approval gateway peer unavailable code=${safeErrorCode(error)}`)
      approvalRelay.peer = undefined
    }
    return approvalRelay.peer
  }

  function normalizeApprovalFrame(frame) {
    if (!isRecord(frame) || frame.type !== 'waterfall' || frame.event !== 'approval/request') return null
    if (typeof frame.eventId !== 'string' || frame.eventId === '') return null
    const rawAgent = boundedText(frame.agentId).replace(/^session:/, '')
    if (rawAgent === '') return null
    const request = isRecord(frame.request) ? frame.request : {}
    const toolName = boundedText(request.toolName).slice(0, 120)
    if (toolName === '') return null
    return {
      eventId: frame.eventId,
      sessionId: rawAgent,
      toolName,
      callId: boundedText(request.callId).slice(0, 180),
      reason: boundedText(request.reason).slice(0, 800),
      receivedAt: Date.now(),
    }
  }

  function trimPendingApprovals() {
    while (approvalRelay.pending.size > MAX_PENDING_APPROVALS) {
      const oldest = approvalRelay.pending.keys().next().value
      if (oldest === undefined) break
      approvalRelay.pending.delete(oldest)
    }
  }

  function handleApprovalGatewayFrame(frame) {
    if (!isRecord(frame)) return
    if (frame.type === 'ready' && typeof frame.clientId === 'string' && frame.clientId !== '') {
      approvalRelay.clientId = frame.clientId
      approvalRelay.ready = true
      approvalRelay.everReady = true
      approvalRelay.lastError = ''
      logInfo('approval gateway events client ready')
      return
    }
    if (frame.type === 'cancel' && typeof frame.eventId === 'string') {
      approvalRelay.pending.delete(frame.eventId)
      return
    }
    const item = normalizeApprovalFrame(frame)
    if (!item) return
    if (!approvalRelay.pending.has(item.eventId)) approvalRelay.pending.set(item.eventId, item)
    trimPendingApprovals()
    logInfo(`approval gateway pending tool=${item.toolName}`)
  }

  async function runApprovalGatewaySubscription(runtime = ctx) {
    const signal = approvalRelay.abort.signal
    let failures = 0
    while (!signal.aborted && !closing) {
      try {
        const gateway = runtime.typertGateway ?? runtime.get?.('typertGateway')
        if (!gateway || typeof gateway.wireStream?.open !== 'function') throw new Error('gateway_unavailable')
        approvalRelay.gateway = gateway
        const peer = approvalGatewayPeer(runtime)
        if (!peer) throw new Error(`approval_peer_unavailable:${approvalRelay.lastError}`)
        const emptyUplink = (async function* emptyApprovalUplink() {})()
        const stream = await gateway.wireStream.open('$events', { args: {} }, emptyUplink, peer, signal)
        for await (const frame of stream) {
          if (signal.aborted || closing) break
          try { handleApprovalGatewayFrame(frame) } catch (error) { logWarn(`approval frame ignored code=${safeErrorCode(error)}`) }
        }
        if (!signal.aborted && !closing) approvalRelay.lastError = 'stream_ended'
      } catch (error) {
        if (!signal.aborted && !closing) approvalRelay.lastError = safeErrorCode(error)
      }
      approvalRelay.ready = false
      approvalRelay.clientId = ''
      approvalRelay.pending.clear()
      approvalRelay.answering.clear()
      if (signal.aborted || closing) break
      failures += 1
      const delay = approvalRelay.everReady ? Math.min(3000 * (2 ** Math.min(failures, 4)), 30000) : Math.min(1000 * failures, 5000)
      await new Promise((resolve) => { const timer = setTimeout(resolve, delay); timer.unref?.(); signal.addEventListener('abort', () => { clearTimeout(timer); resolve() }, { once: true }) })
    }
  }

  async function submitApprovalDecision(entry, decision) {
    if (approvalRelay.answering.has(entry.eventId)) {
      return { ok: false, pending: true, code: 'approval_in_progress', message: '该审批正在提交，本次重复请求未发送到 DSH 网关；请稍候刷新状态。' }
    }
    if (!approvalRelay.ready || approvalRelay.clientId === '') {
      return { ok: false, pending: true, code: 'approval_channel_not_ready', message: '审批网关通道尚未就绪，本次决定未提交；请稍后刷新重试。' }
    }
    approvalRelay.answering.add(entry.eventId)
    try {
      const gateway = approvalRelay.gateway ?? ctx.get('typertGateway')
      if (!gateway || typeof gateway.dispatchRpc !== 'function') return { ok: false, pending: false, message: '当前 DSH 未提供审批网关应答入口。' }
      const args = { clientId: approvalRelay.clientId, eventId: entry.eventId, outcome: { kind: 'result', value: decision } }
      // Compiled gateway methods may report a shorter Function.length; this DSH
      // generation always takes (endpoint, payload, signal, peer).
      const full = await gateway.dispatchRpc('$events/result', { args }, undefined, approvalRelay.peer)
      if (full?.ok === true) {
        approvalRelay.pending.delete(entry.eventId)
        return { ok: true, pending: true, message: decision === 'allowed-once' ? '已提交「允许一次」，由 DSH 网关结算；其他客户端将自动收卡。' : '已提交「拒绝此次调用」，由 DSH 网关结算；其他客户端将自动收卡。' }
      }
      const code = boundedText(full?.error?.code || full?.error || 'gateway_rejected').slice(0, 80)
      logWarn(`approval result rejected code=${code}`)
      const notPending = /not.?pending|not.?found|already|settled|unknown.?event/i.test(code)
      if (notPending) approvalRelay.pending.delete(entry.eventId)
      return { ok: false, pending: !notPending, code: notPending ? 'approval_not_pending' : code, message: notPending ? '审批已由桌面或其他客户端处理、已取消，或网关不再接受该应答。' : `网关未接受本次提交（${code}）；未自动重试，请以刷新后的待办与桌面状态为准。` }
    } catch (error) {
      const code = safeErrorCode(error)
      logWarn(`approval result unconfirmed code=${code}`)
      return { ok: false, pending: true, code: 'approval_unconfirmed', message: '审批提交结果未确认，未自动重试；请以刷新后的待办与桌面/DSH会话状态为准。' }
    } finally {
      approvalRelay.answering.delete(entry.eventId)
    }
  }

  function handleApprovalListRequest(req, res, url) {
    requireBearer(req)
    if (req.method !== 'GET') { sessionModelError(res, 405, 'method_not_allowed', 'Use GET for /shengtan/approvals.'); return }
    const sessionId = normalizeSessionId(url.searchParams.get('sessionId') || '')
    if (sessionId === '') { sessionModelError(res, 400, 'invalid_session', '缺少有效的 sessionId。'); return }
    const pending = [...approvalRelay.pending.values()].filter((item) => item.sessionId === sessionId)
      .map((item) => ({ eventId: item.eventId, toolName: item.toolName, callId: item.callId, reason: item.reason, receivedAt: item.receivedAt }))
    sendJson(res, 200, {
      status: 'ok', channelReady: approvalRelay.ready, channelError: approvalRelay.ready ? '' : approvalRelay.lastError, live: liveAgentFor(sessionId) !== undefined, pending, readOnly: false,
      message: approvalRelay.ready ? (pending.length > 0 ? '当前会话有待处理审批。' : '当前会话没有待处理审批。') : '主机审批网关通道尚未就绪；桌面审批不受影响。',
    }, { 'Cache-Control': 'no-store' })
  }

  // R187 first official-client transport primitive. Submit the user's recognized text through
  // DSH's SessionCommands.prompt instead of inventing a fresh chat or writing directly into an
  // Agent inbox. The official controller owns admission/queueing and broadcasts the user event
  // to all attached clients (including desktop). This endpoint returns only the official
  // acceptance receipt; it never generates or reformats an assistant reply.
  async function handleOfficialPromptRequest(req, res) {
    requireBearer(req)
    if (req.method !== 'POST') { sessionModelError(res, 405, 'method_not_allowed', 'Use POST for /shengtan/official/prompt.'); return }
    let body
    try { body = await readJsonBody(req, config.maxBodyBytes) } catch (error) { if (error instanceof BridgeError && error.status === 413) req.resume(); throw error }
    const sessionId = normalizeSessionId(isRecord(body) ? body.sessionId : '')
    const text = isRecord(body) && typeof body.text === 'string' ? body.text.trim() : ''
    const mode = isRecord(body) && typeof body.mode === 'string' ? body.mode : 'queue'
    if (sessionId === '' || text === '' || text.length > 12000) { sessionModelError(res, 400, 'invalid_official_prompt', '缺少有效的 sessionId 或文本内容。'); return }
    if (mode !== 'queue') { sessionModelError(res, 400, 'invalid_prompt_mode', '语音输入只允许通过官方队列提交。'); return }
    if (liveAgentFor(sessionId) === undefined) { sessionModelError(res, 409, 'official_session_not_live', '只能向当前实时打开的桌面会话提交语音输入。'); return }
    const gateway = approvalRelay.gateway ?? ctx.get('typertGateway')
    if (!gateway || typeof gateway.dispatchRpc !== 'function' || approvalRelay.peer === undefined) { sessionModelError(res, 503, 'official_transport_unavailable', '当前 DSH 未提供正式客户端传输入口。'); return }
    const requestId = randomUUID()
    try {
      const full = await gateway.dispatchRpc('session/prompt', { args: { request: { requestId, sessionId, mode: 'queue', content: [{ type: 'text', text }] } } }, undefined, approvalRelay.peer)
      if (full?.ok === true && full.value?.accepted === true) {
        sendJson(res, 200, { status: 'ok', requestId, sessionId, accepted: true, transport: 'official-session-prompt', message: '已提交到当前 DSH 会话的官方输入队列。' }, { 'Cache-Control': 'no-store' })
        logInfo(`official prompt accepted session=${sessionId} request=${requestId}`)
      } else {
        const code = boundedText(full?.error?.code || 'official_prompt_rejected').slice(0, 100)
        sessionModelError(res, /not-found|busy|unavailable|invalid/.test(code) ? 409 : 502, code, 'DSH 会话控制器未接受这次语音输入；没有创建替代会话。')
      }
    } catch (error) {
      logWarn(`official prompt failed code=${safeErrorCode(error)}`)
      sessionModelError(res, 502, 'official_prompt_unconfirmed', '官方输入提交结果未确认，未自动重试；请查看桌面会话状态。')
    }
  }

  // R188: official session.follow projection. This is a transport relay only: the Host emits
  // the opening snapshot, ordered durable events and optional assistant-stream frames; the
  // bridge never synthesizes content. F300 consumes these NDJSON frames as the authoritative
  // view of the same live session shown on desktop.
  async function handleOfficialEventsRequest(req, res, url) {
    requireBearer(req)
    if (req.method !== 'GET') { sessionModelError(res, 405, 'method_not_allowed', 'Use GET for /shengtan/official/events.'); return }
    const sessionId = normalizeSessionId(url.searchParams.get('sessionId') || '')
    if (sessionId === '') { sessionModelError(res, 400, 'invalid_official_events', '缺少有效的 sessionId。'); return }
    if (liveAgentFor(sessionId) === undefined) { sessionModelError(res, 409, 'official_session_not_live', '只能订阅当前实时打开的桌面会话。'); return }
    const gateway = approvalRelay.gateway ?? ctx.get('typertGateway')
    if (!gateway || typeof gateway.wireStream?.open !== 'function' || approvalRelay.peer === undefined) { sessionModelError(res, 503, 'official_transport_unavailable', '当前 DSH 未提供正式客户端事件流。'); return }
    const abort = new AbortController()
    const onClose = () => abort.abort()
    res.once('close', onClose)
    let started = false
    try {
      const emptyUplink = (async function* officialEventsEmptyUplink() {})()
      const stream = await gateway.wireStream.open('session/follow', { args: { request: { address: { kind: 'session', sessionId }, activate: true, assistantStream: true } } }, emptyUplink, approvalRelay.peer, abort.signal)
      res.writeHead(200, { 'Content-Type': 'application/x-ndjson; charset=utf-8', 'Cache-Control': 'no-store', 'X-Accel-Buffering': 'no' })
      started = true
      for await (const frame of stream) {
        if (abort.signal.aborted || res.destroyed) break
        res.write(JSON.stringify({ official: 'session/follow', sessionId, frame }) + '\n')
      }
      if (!res.destroyed && !res.writableEnded) res.end()
    } catch (error) {
      logWarn(`official events failed code=${safeErrorCode(error)}`)
      if (!started && !res.headersSent) sessionModelError(res, 502, 'official_events_unavailable', '未能打开官方会话实时事件流；未创建替代会话。')
      else if (!res.writableEnded) res.end(JSON.stringify({ official: 'session/follow', sessionId, error: { code: 'stream_unavailable', message: '官方事件流中断，请重新连接。' } }) + '\n')
    } finally {
      res.removeListener('close', onClose)
      abort.abort()
    }
  }

  async function handleApprovalDecisionRequest(req, res) {
    requireBearer(req)
    if (req.method !== 'POST') { sessionModelError(res, 405, 'method_not_allowed', 'Use POST for /shengtan/approval.'); return }
    let body
    try { body = await readJsonBody(req, config.maxBodyBytes) } catch (error) { if (error instanceof BridgeError && error.status === 413) req.resume(); throw error }
    const sessionId = normalizeSessionId(isRecord(body) ? body.sessionId : '')
    const eventId = isRecord(body) && typeof body.eventId === 'string' ? body.eventId : ''
    const decision = isRecord(body) && typeof body.decision === 'string' ? body.decision : ''
    if (sessionId === '' || eventId === '') { sessionModelError(res, 400, 'invalid_approval', '缺少有效的 sessionId 或 eventId。'); return }
    if (decision !== 'allowed-once' && decision !== 'rejected') { sessionModelError(res, 400, 'invalid_approval_decision', 'decision 只能是 allowed-once 或 rejected。'); return }
    const entry = approvalRelay.pending.get(eventId)
    if (!approvalRelay.ready || !entry || entry.sessionId !== sessionId) {
      sessionModelError(res, 409, 'approval_not_pending', '该审批已由桌面或其他客户端处理、已取消，或不属于当前会话。');
      return
    }
    const result = await submitApprovalDecision(entry, decision)
    if (result.ok) {
      sendJson(res, 200, { status: 'ok', eventId, sessionId, decision, confirmed: true, message: result.message }, { 'Cache-Control': 'no-store' })
      logInfo(`approval submitted decision=${decision}`)
    } else {
      sessionModelError(res, result.pending ? 503 : 409, result.code || (result.pending ? 'approval_unconfirmed' : 'approval_not_pending'), result.message, { eventId })
    }
  }

  // -------------------------------------------------------------------------
  // R158: DSH Agent Teams switch for the live root session.
  // Uses the documented agentTeams.isEnabled()/setEnabled(agent, enabled) API.
  // The selection is a `team/mode` event in the Session log; no task, child
  // agent or conversation history is deleted when the switch is turned off.
  // -------------------------------------------------------------------------

  function teamService() {
    const service = optionalHostService('agentTeams');
    if (!service || typeof service.isEnabled !== 'function' || typeof service.setEnabled !== 'function') return undefined;
    return service;
  }

  function teamError(res, status, code, message) {
    sendJson(res, status, { status: 'error', error: { code, message } }, { 'Cache-Control': 'no-store' });
  }

  function teamModeMessage(enabled, persisted) {
    const state = enabled ? '已开启' : '已关闭';
    const detail = enabled
      ? '当前实时会话的后续步骤可使用共享任务板与子代理协作。'
      : '后续步骤不再提供团队工具与协作提示；已有任务与子代理保留。';
    return persisted ? `智能团队协作${state}。${detail}` : `智能团队协作已${enabled ? '生效为开启' : '生效为关闭'}，但主机暂未确认写入；请稍后重试保存。`;
  }

  async function handleTeamRequest(req, res, url) {
    if (req.method !== 'GET' && req.method !== 'POST') {
      sendJson(res, 405, { status: 'error', error: { code: 'method_not_allowed', message: 'Use GET or POST for /shengtan/team.' } }, { Allow: 'GET, POST' });
      return;
    }
    requireBearer(req);
    let body = null;
    if (req.method === 'POST') {
      try {
        body = await readJsonBody(req, config.maxBodyBytes);
      } catch (error) {
        if (error instanceof BridgeError && error.status === 413) req.resume();
        throw error;
      }
    }
    const sessionId = req.method === 'GET'
      ? normalizeSessionId(url.searchParams.get('sessionId') || '')
      : normalizeSessionId(isRecord(body) ? body.sessionId : '');
    if (sessionId === '') {
      teamError(res, 400, 'invalid_session', '缺少有效的 sessionId。');
      return;
    }
    const teams = teamService();
    if (!teams) {
      teamError(res, 503, 'team_unavailable', '当前 DSH 未提供智能团队协作服务。');
      return;
    }
    const agent = liveAgentFor(sessionId);
    if (!agent) {
      sendJson(res, 200, {
        status: 'ok',
        live: false,
        enabled: null,
        message: '当前会话未在主机上实时运行，暂时无法读取或切换智能团队协作。',
      }, { 'Cache-Control': 'no-store' });
      return;
    }
    let before;
    try {
      before = teams.isEnabled(agent) === true;
    } catch (error) {
      logWarn(`team state read failed code=${safeErrorCode(error)}`);
      teamError(res, 503, 'team_state_unavailable', '无法读取当前会话的智能团队协作状态，请稍后重试。');
      return;
    }
    if (req.method === 'GET') {
      sendJson(res, 200, {
        status: 'ok',
        live: true,
        enabled: before,
        persisted: true,
        message: teamModeMessage(before, true),
      }, { 'Cache-Control': 'no-store' });
      return;
    }
    if (!isRecord(body) || typeof body.enabled !== 'boolean') {
      teamError(res, 400, 'invalid_enabled', 'enabled 必须是布尔值 true 或 false。');
      return;
    }
    const requested = body.enabled;
    let failure = null;
    try {
      await teams.setEnabled(agent, requested);
    } catch (error) {
      failure = error;
    }
    let actual = null;
    try {
      actual = teams.isEnabled(agent) === true;
    } catch {
      actual = null;
    }
    if (failure === null && actual === requested) {
      const changed = before !== actual;
      sendJson(res, 200, {
        status: 'ok',
        live: true,
        enabled: actual,
        requested,
        changed,
        persisted: true,
        message: teamModeMessage(actual, true),
      }, { 'Cache-Control': 'no-store' });
      if (changed) logInfo(`team mode session=${sessionId} enabled=${actual}`);
      return;
    }
    if (failure !== null && actual === requested) {
      // DSH documents that a selection already appended remains active even when the durable
      // flush fails. Report that the switch took effect but is not yet confirmed durable; a
      // retry of the same value flushes again without appending a duplicate mode event.
      logWarn(`team mode active but persistence unconfirmed code=${safeErrorCode(failure)}`);
      sendJson(res, 200, {
        status: 'ok',
        live: true,
        enabled: actual,
        requested,
        changed: before !== actual,
        persisted: false,
        message: teamModeMessage(actual, false),
      }, { 'Cache-Control': 'no-store' });
      return;
    }
    if (failure !== null) {
      const rawCode = isRecord(failure) && typeof failure.code === 'string' ? failure.code : '';
      logWarn(`team mode switch failed code=${safeErrorCode(failure)}`);
      if (rawCode === 'TEAM_LEAD_REQUIRED') {
        teamError(res, 409, 'team_lead_required', '只有实时会话的根 Agent 可以切换智能团队协作。');
      } else {
        teamError(res, 503, 'team_toggle_failed', '切换智能团队协作失败，当前状态未改变，请稍后重试。');
      }
      return;
    }
    logWarn('team mode switch was not reflected by isEnabled()');
    teamError(res, 503, 'team_state_unconfirmed', 'DSH 未确认智能团队协作的切换结果，请稍后刷新状态。');
  }

  // -------------------------------------------------------------------------
  // R159: context usage and explicit manual compaction for the live session.
  // Reads tokenMeter projections and calls the DSH ManualCompactAgentContext
  // API (compaction.compactNow). The engine owns selection, summary, balanced
  // replacement, locking and rollback semantics; this bridge only orchestrates
  // one user-requested run, a bounded timeout and concise result statistics.
  // -------------------------------------------------------------------------

  const COMPACT_TIMEOUT_MS = 10 * 60_000;

  function finiteNonNegative(value) {
    return typeof value === 'number' && Number.isFinite(value) && value >= 0 ? Math.trunc(value) : null;
  }

  function contextError(res, status, code, message, extra = {}) {
    sendJson(res, status, { status: 'error', error: { code, message }, ...extra }, { 'Cache-Control': 'no-store' });
  }

  /** Cheap-ish detached usage snapshot; a failed meter must never block compaction itself. */
  function contextSnapshot(agent) {
    const meter = optionalHostService('tokenMeter');
    if (!meter || typeof meter.contextPressure !== 'function') return { available: false, pressure: null };
    let raw = {};
    try {
      raw = meter.contextPressure(agent.session);
    } catch (error) {
      logWarn(`context pressure unavailable code=${safeErrorCode(error)}`);
      return { available: false, pressure: null };
    }
    const pressure = {
      pressureTokens: finiteNonNegative(raw?.pressureTokens),
      projectedTokens: finiteNonNegative(raw?.projectedTokens),
      contextWindow: finiteNonNegative(raw?.contextWindow),
      surfaceTokens: null,
      nodes: null,
    };
    if (typeof meter.measure === 'function') {
      try {
        const measured = meter.measure(agent.session);
        pressure.surfaceTokens = finiteNonNegative(measured?.totalTokens);
        pressure.nodes = Array.isArray(measured?.nodes) ? measured.nodes.length : null;
      } catch (error) {
        logWarn(`context measurement unavailable code=${safeErrorCode(error)}`);
      }
    }
    return { available: true, pressure };
  }

  /**
   * DSH web/desktop presets isolate the concrete compaction engine inside each live Agent's
   * scoped `agent.ctx`; a host that mounts it at root still works through the fallback.
   */
  function compactionServiceFor(agent) {
    try {
      const presets = optionalHostService('agentPresets');
      if (presets && typeof presets.serviceFor === 'function') {
        const scoped = presets.serviceFor(agent, 'compaction');
        if (scoped && typeof scoped.compactNow === 'function') return scoped;
      }
    } catch { /* fall through to context properties */ }
    const contexts = [agent && agent.ctx, ctx];
    for (const context of contexts) {
      if (!context) continue;
      let service;
      try {
        service = typeof context.get === 'function' ? context.get('compaction') : undefined;
      } catch { /* try the property fallback */ }
      if (!service) {
        try { service = context.compaction; } catch { service = undefined; }
      }
      if (service && typeof service.compactNow === 'function') return service;
    }
    return undefined;
  }

  function compactionReady(agent) {
    return agent && typeof agent.runMaintenance === 'function' ? compactionServiceFor(agent) : undefined;
  }

  async function handleContextRequest(req, res, url) {
    requireBearer(req);
    if (req.method !== 'GET') {
      sendJson(res, 405, { status: 'error', error: { code: 'method_not_allowed', message: 'Use GET for /shengtan/context.' } }, { Allow: 'GET' });
      return;
    }
    const sessionId = normalizeSessionId(url.searchParams.get('sessionId') || '');
    if (sessionId === '') {
      contextError(res, 400, 'invalid_session', '缺少有效的 sessionId。');
      return;
    }
    const agent = liveAgentFor(sessionId);
    if (!agent) {
      sendJson(res, 200, {
        status: 'ok',
        live: false,
        available: false,
        canCompact: false,
        pressure: null,
        message: '当前会话未在主机上实时运行，暂时无法读取上下文占用或压缩。',
      }, { 'Cache-Control': 'no-store' });
      return;
    }
    const snapshot = contextSnapshot(agent);
    sendJson(res, 200, {
      status: 'ok',
      live: true,
      available: snapshot.available,
      canCompact: compactionReady(agent) !== undefined,
      pressure: snapshot.pressure,
      message: snapshot.available
        ? (compactionReady(agent) !== undefined ? '已读取实时上下文占用。' : '已读取上下文占用；当前 DSH 未提供手动压缩能力。')
        : '当前 DSH 未提供上下文计量服务。',
      ...(compactionServiceFor(agent) === undefined ? { compactService: false } : {}),
    }, { 'Cache-Control': 'no-store' });
  }

  async function handleCompactRequest(req, res) {
    requireBearer(req);
    if (req.method !== 'POST') {
      sendJson(res, 405, { status: 'error', error: { code: 'method_not_allowed', message: 'Use POST for /shengtan/compact.' } }, { Allow: 'POST' });
      return;
    }
    let body;
    try {
      body = await readJsonBody(req, config.maxBodyBytes);
    } catch (error) {
      if (error instanceof BridgeError && error.status === 413) req.resume();
      throw error;
    }
    const sessionId = normalizeSessionId(isRecord(body) ? body.sessionId : '');
    if (sessionId === '') {
      contextError(res, 400, 'invalid_session', '缺少有效的 sessionId。');
      return;
    }
    const agent = liveAgentFor(sessionId);
    if (!agent) {
      contextError(res, 409, 'agent_not_live', '当前会话未在主机上实时运行，无法压缩上下文。请在声谈主界面先进行一次语音对话建立实时会话后再试。');
      return;
    }
    const service = compactionReady(agent);
    if (!service) {
      contextError(res, 503, 'compaction_unavailable', '当前 DSH 未提供手动上下文压缩能力。');
      return;
    }
    const before = contextSnapshot(agent);
    const controller = new AbortController();
    let reason = '';
    const onClose = () => {
      if (!res.writableEnded) {
        reason = 'client_closed';
        try { controller.abort(new Error('client_closed')); } catch { /* already aborted */ }
      }
    };
    res.on('close', onClose);
    const timer = setTimeout(() => {
      reason = 'timeout';
      try { controller.abort(new Error('bridge_compaction_timeout')); } catch { /* already aborted */ }
    }, COMPACT_TIMEOUT_MS);
    timer.unref?.();
    const startedAt = Date.now();
    try {
      const result = await service.compactNow(agent, controller.signal);
      const elapsedMs = Math.max(0, Date.now() - startedAt);
      const after = contextSnapshot(agent);
      if (result === null || result === undefined) {
        sendJson(res, 200, {
          status: 'ok',
          live: true,
          compacted: false,
          elapsedMs,
          before,
          after,
          message: '当前没有可安全压缩的历史，上下文保持不变。',
        }, { 'Cache-Control': 'no-store' });
        logInfo(`compact session=${sessionId} noop elapsedMs=${elapsedMs}`);
        return;
      }
      const shadowedTokenCount = finiteNonNegative(result.shadowedTokenCount) ?? 0;
      const shadowedMessages = Array.isArray(result.shadowedSeqs) ? result.shadowedSeqs.length : null;
      const sec = Math.max(0.1, elapsedMs / 1000);
      sendJson(res, 200, {
        status: 'ok',
        live: true,
        compacted: true,
        elapsedMs,
        before,
        after,
        result: {
          shadowedTokenCount,
          shadowedMessages,
          startSeq: finiteNonNegative(result.startSeq),
          endSeq: finiteNonNegative(result.endSeq),
          summarySeq: finiteNonNegative(result.summarySeq),
        },
        message: `上下文已压缩：${shadowedTokenCount.toLocaleString('en-US')} tokens 的较早历史已替换为摘要，用时 ${sec.toFixed(1)} 秒。`,
      }, { 'Cache-Control': 'no-store' });
      logInfo(`compact session=${sessionId} compacted=true shadowedTokens=${shadowedTokenCount} elapsedMs=${elapsedMs}`);
    } catch (error) {
      const elapsedMs = Math.max(0, Date.now() - startedAt);
      const rawCode = isRecord(error) && typeof error.code === 'string' ? error.code : '';
      const after = contextSnapshot(agent);
      logWarn(`compact session=${sessionId} failed reason=${reason || 'engine'} code=${rawCode || safeErrorCode(error)} elapsedMs=${elapsedMs}`);
      const extra = { live: true, before, after, elapsedMs };
      if (reason === 'timeout') {
        contextError(res, 504, 'compaction_timeout', '压缩上下文超时，已请求取消；请刷新上下文状态确认结果后重试。', extra);
      } else if (reason === 'client_closed') {
        // The client socket is already gone; do not attempt a response.
      } else if (rawCode === 'busy') {
        contextError(res, 409, 'compaction_busy', '当前会话正在处理或已有压缩任务，请等当前回合结束后再试。', extra);
      } else if (rawCode === 'cancelled') {
        contextError(res, 409, 'compaction_cancelled', '压缩已取消；失败尝试不会替代原历史，请刷新状态后决定是否重试。', extra);
      } else if (rawCode === 'changed') {
        contextError(res, 409, 'compaction_changed', '压缩期间会话历史发生变化，本次未提交；请稍后重试。', extra);
      } else if (rawCode === 'summary') {
        contextError(res, 503, 'compaction_not_smaller', 'DSH 未能生成更小的摘要，本次未提交，上下文保持不变。', extra);
      } else if (rawCode === 'persistence') {
        contextError(res, 503, 'compaction_persistence', '压缩结果未能确认持久化；请刷新上下文状态后再决定是否重试。', extra);
      } else {
        contextError(res, 503, 'compaction_failed', '压缩上下文失败，请刷新状态后重试。', extra);
      }
    } finally {
      clearTimeout(timer);
      res.removeListener('close', onClose);
    }
  }

  // -------------------------------------------------------------------------
  // R160: per-live-session permission preset selection (read + switch).
  // Uses DSH permissionPresets.catalog/current/setPreset. A switch appends
  // permission/preset + changed sandbox/approval knob events to that Session;
  // it is not a global default change and cannot target persisted-only sessions.
  // -------------------------------------------------------------------------

  function permissionService() {
    const service = optionalHostService('permissionPresets');
    if (!service
      || typeof service.catalog !== 'function'
      || typeof service.current !== 'function'
      || typeof service.setPreset !== 'function'
      || typeof service.optionOf !== 'function') return undefined;
    return service;
  }

  function permissionError(res, status, code, message, extra = {}) {
    sendJson(res, status, { status: 'error', error: { code, message }, ...extra }, { 'Cache-Control': 'no-store' });
  }

  function permissionOption(service, value) {
    const key = boundedText(String(value ?? ''), 128);
    if (key === '') return null;
    let raw;
    try { raw = service.optionOf(key); } catch { raw = null; }
    const option = {
      value: key,
      name: boundedText(raw && raw.name, 120) || key,
    };
    const description = boundedText(raw && raw.description, 320);
    if (description !== '') option.description = description;
    try {
      const spec = service.resolve(key);
      const sandbox = boundedText(spec && spec.sandbox, 64);
      const approval = boundedText(spec && spec.approval, 64);
      if (sandbox !== '') option.sandbox = sandbox;
      if (approval !== '') option.approval = approval;
    } catch { /* derived custom/auto may not resolve to a configured bundle */ }
    return option;
  }

  async function permissionCatalog(service) {
    let raw;
    try {
      raw = await service.catalog();
    } catch (error) {
      logWarn(`permission catalog unavailable code=${safeErrorCode(error)}`);
      throw new BridgeError(503, 'permissions_unavailable', 'DSH 权限预设目录暂时不可用，请稍后重试。', 'server_error');
    }
    const options = [];
    const seen = new Set();
    if (isRecord(raw) && Array.isArray(raw.options)) {
      for (const item of raw.options) {
        const value = isRecord(item) ? boundedText(String(item.value ?? ''), 128) : '';
        if (value === '' || seen.has(value)) continue;
        seen.add(value);
        const option = permissionOption(service, value);
        if (option) options.push(option);
        if (options.length >= 32) break;
      }
    }
    return { options, defaultPreset: isRecord(raw) ? boundedText(String(raw.defaultPreset ?? ''), 128) : '' };
  }

  function sendPermissionFailure(res, error) {
    if (error instanceof BridgeError) {
      permissionError(res, error.status, error.code, error.message);
      return;
    }
    logWarn(`permission endpoint failed code=${safeErrorCode(error)}`);
    permissionError(res, 500, 'permission_internal_error', '权限操作未能完成，请稍后重试。');
  }

  async function handlePermissionsRequest(req, res, url) {
    requireBearer(req);
    if (req.method !== 'GET') {
      sendJson(res, 405, { status: 'error', error: { code: 'method_not_allowed', message: 'Use GET for /shengtan/permissions.' } }, { Allow: 'GET' });
      return;
    }
    try {
      const sessionId = normalizeSessionId(url.searchParams.get('sessionId') || '');
      if (sessionId === '') { permissionError(res, 400, 'invalid_session', '缺少有效的 sessionId。'); return; }
      const service = permissionService();
      if (!service) { permissionError(res, 503, 'permissions_unavailable', '当前 DSH 未提供权限预设服务。'); return; }
      const catalog = await permissionCatalog(service);
      const agent = liveAgentFor(sessionId);
      if (!agent) {
        sendJson(res, 200, {
          status: 'ok', live: false, available: true, currentValue: null, currentOption: null,
          options: catalog.options, defaultPreset: catalog.defaultPreset,
          message: '当前会话未在主机上实时运行，暂时无法读取或切换权限预设。',
        }, { 'Cache-Control': 'no-store' });
        return;
      }
      let current;
      try {
        current = boundedText(String(service.current(agent.session) ?? ''), 128);
      } catch (error) {
        logWarn(`permission current read failed code=${safeErrorCode(error)}`);
        permissionError(res, 503, 'permission_state_unavailable', '无法读取当前会话的权限预设，请稍后重试。');
        return;
      }
      if (current === '') { permissionError(res, 503, 'permission_state_unavailable', 'DSH 未返回当前权限预设。'); return; }
      sendJson(res, 200, {
        status: 'ok', live: true, available: true, currentValue: current,
        currentOption: permissionOption(service, current),
        options: catalog.options, defaultPreset: catalog.defaultPreset,
        message: `当前权限预设：${permissionOption(service, current)?.name || current}。`,
      }, { 'Cache-Control': 'no-store' });
    } catch (error) {
      sendPermissionFailure(res, error);
    }
  }

  async function handlePermissionRequest(req, res) {
    requireBearer(req);
    if (req.method !== 'POST') {
      sendJson(res, 405, { status: 'error', error: { code: 'method_not_allowed', message: 'Use POST for /shengtan/permission.' } }, { Allow: 'POST' });
      return;
    }
    let body;
    try {
      body = await readJsonBody(req, config.maxBodyBytes);
    } catch (error) {
      if (error instanceof BridgeError && error.status === 413) req.resume();
      throw error;
    }
    try {
      const sessionId = normalizeSessionId(isRecord(body) ? body.sessionId : '');
      if (sessionId === '') { permissionError(res, 400, 'invalid_session', '缺少有效的 sessionId。'); return; }
      if (!isRecord(body) || typeof body.preset !== 'string') {
        permissionError(res, 400, 'invalid_preset', 'preset 必须是非空的权限预设名称。');
        return;
      }
      const requested = boundedText(body.preset, 128);
      if (requested === '') { permissionError(res, 400, 'invalid_preset', 'preset 必须是非空的权限预设名称。'); return; }
      const service = permissionService();
      if (!service) { permissionError(res, 503, 'permissions_unavailable', '当前 DSH 未提供权限预设服务。'); return; }
      const agent = liveAgentFor(sessionId);
      if (!agent) {
        permissionError(res, 409, 'agent_not_live', '当前会话未在主机上实时运行，无法切换权限预设。请先在声谈完成一次语音对话建立实时会话后再试。');
        return;
      }
      const catalog = await permissionCatalog(service);
      const target = catalog.options.find((item) => item.value === requested);
      if (!target) {
        permissionError(res, 400, 'invalid_preset', '所选权限预设当前不可用，请刷新权限列表后重试。', { options: catalog.options });
        return;
      }
      let before;
      try {
        before = boundedText(String(service.current(agent.session) ?? ''), 128);
      } catch (error) {
        logWarn(`permission current read failed code=${safeErrorCode(error)}`);
        permissionError(res, 503, 'permission_state_unavailable', '无法读取当前会话的权限预设，请稍后重试。');
        return;
      }
      const unchanged = before === requested;
      let failure = null;
      if (!unchanged) {
        try {
          await service.setPreset({ sessionId, preset: requested });
        } catch (error) {
          failure = error;
        }
      }
      let actual;
      try {
        actual = boundedText(String(service.current(agent.session) ?? ''), 128);
      } catch {
        actual = '';
      }
      const actualOption = actual === '' ? null : permissionOption(service, actual);
      const actualName = actualOption?.name || actual || '未知';
      if (failure === null && actual === requested) {
        sendJson(res, 200, {
          status: 'ok', live: true, currentValue: actual, currentOption: actualOption,
          options: catalog.options,
          requested, changed: !unchanged,
          message: unchanged
            ? `当前已是权限预设「${actualName}」，未重复写入。`
            : `权限预设已切换为「${actualName}」，仅对当前实时会话生效。`,
        }, { 'Cache-Control': 'no-store' });
        if (!unchanged) logInfo(`permission preset session=${sessionId} from=${before} to=${actual}`);
        return;
      }
      const code = failure !== null && typeof failure === 'object' && typeof failure.code === 'string'
        ? boundedText(failure.code, 80) : 'unknown';
      logWarn(`permission switch failed session=${sessionId} requested=${requested} actual=${actual || 'unknown'} code=${code}`);
      if (failure !== null && actual === requested) {
        permissionError(res, 503, 'permission_state_unconfirmed',
          `DSH 报告切换异常，但当前读取到权限为「${actualName}」，请刷新核对后重试。`,
          { live: true, currentValue: actual || null, currentOption: actualOption, options: catalog.options, requested, before });
      } else {
        permissionError(res, 409, 'permission_switch_failed',
          `切换权限预设失败；当前会话权限为「${actualName}」，请核对后重试。`,
          { live: true, currentValue: actual || null, currentOption: actualOption, options: catalog.options, requested, before });
      }
    } catch (error) {
      sendPermissionFailure(res, error);
    }
  }

  // R161: read-only host attachment inventory and exact-object binary download for F300 saves.
  function handleAttachmentListRequest(req, res, url) {
    requireBearer(req);
    if (req.method !== 'GET') {
      sendJson(res, 405, { status: 'error', error: { code: 'method_not_allowed', message: 'Use GET for /shengtan/attachments.' } }, { Allow: 'GET' });
      return;
    }
    const parsedLimit = Number.parseInt(url.searchParams.get('limit') || '', 10);
    const parsedOffset = Number.parseInt(url.searchParams.get('offset') || '', 10);
    const view = inspectAttachmentObjects(attachmentObjectsRoot(), {
      limit: Number.isFinite(parsedLimit) ? parsedLimit : 20,
      offset: Number.isFinite(parsedOffset) ? parsedOffset : 0,
    });
    sendJson(res, 200, {
      status: 'ok',
      readOnly: true,
      maxObjectBytes: MAX_ATTACHMENT_BYTES,
      note: 'DSH 主机附件库由主机管理；可点按保存本机副本，声谈不删除主机对象。',
      ...view,
    }, { 'Cache-Control': 'no-store' });
  }

  function handleAttachmentDownloadRequest(req, res, id) {
    requireBearer(req);
    if (req.method !== 'GET') {
      sendJson(res, 405, { status: 'error', error: { code: 'method_not_allowed', message: 'Use GET for /shengtan/attachments/{id}.' } }, { Allow: 'GET' });
      return;
    }
    if (!ATTACHMENT_ID_PATTERN.test(id)) {
      sendJson(res, 400, { status: 'error', error: { code: 'invalid_attachment_id', message: '附件标识格式无效。' } });
      return;
    }
    const object = readAttachmentObject(attachmentObjectsRoot(), id);
    if (!object) {
      sendJson(res, 404, { status: 'error', error: { code: 'attachment_not_found', message: '主机附件对象不存在、已被移走或超过下载上限。' } });
      return;
    }
    try {
      res.writeHead(200, {
        'Content-Type': object.mediaType,
        'Content-Length': String(object.bytes),
        'Content-Disposition': `attachment; filename="dsh-attachment-${id.slice(0, 12)}.${object.extension}"`,
        'Cache-Control': 'no-store',
        'X-Content-Type-Options': 'nosniff',
      });
      res.end(object.buffer);
    } catch {
      try { res.destroy(); } catch { /* socket already closed */ }
    }
  }

  async function handleSessionsRequest(req, res, url) {
    if (req.method !== 'GET') {
      sendJson(res, 405, openAIError(new BridgeError(405, 'method_not_allowed', 'Use GET for /shengtan/sessions.', 'invalid_request_error')), { Allow: 'GET' });
      return;
    }
    const registry = workspaceRegistryService();
    if (!registry || typeof registry.list !== 'function') {
      throw new BridgeError(503, 'workspace_unavailable', 'DSH 工作区服务不可用。', 'server_error');
    }
    const settings = workspaceConfig();
    const requested = normalizeWorkspaceId(url.searchParams.get('workspaceId') || '');
    let workspace = null;
    if (requested !== '') {
      workspace = typeof registry.get === 'function' ? registry.get(requested) : undefined;
      if (!workspace) throw new BridgeError(404, 'workspace_not_found', '指定的工作区不存在或已被删除。', 'not_found_error');
    } else {
      workspace = registry.list().find((candidate) => sameWorkspacePath(candidate.path, settings.path)) ?? null;
    }
    if (!workspace) {
      sendJson(res, 200, { status: 'ok', workspace: null, sessions: [] }, { 'Cache-Control': 'no-store' });
      return;
    }
    const headers = typeof workspace.getSessionHeaders === 'function' ? workspace.getSessionHeaders() : [];
    const byId = new Map();
    for (const header of Array.isArray(headers) ? headers : []) {
      if (isRecord(header) && typeof header.id === 'string') byId.set(header.id, header);
    }
    const query = sessionQueryService();
    const ids = (Array.isArray(workspace.sessionIds) ? workspace.sessionIds : []).slice(0, 50);
    const sessions = await Promise.all(ids.map(async (id) => {
      let title = '';
      let updatedAt = 0;
      if (query && typeof query.readTitle === 'function') {
        try {
          const snapshot = await query.readTitle(id);
          if (isRecord(snapshot) && typeof snapshot.title === 'string') {
            title = snapshot.title;
            updatedAt = Number(snapshot.updatedAt) || 0;
          }
        } catch { /* title is best-effort metadata */ }
      }
      const header = byId.get(id);
      const createdAt = header && Number.isFinite(Number(header.createdAt)) ? Number(header.createdAt) : 0;
      return {
        id,
        title: title || `会话 ${shortSessionId(id)}`,
        createdAt,
        updatedAt: updatedAt || createdAt,
        cwd: header && typeof header.cwd === 'string' ? header.cwd : workspace.path,
      };
    }));
    sessions.sort((left, right) => (right.updatedAt || right.createdAt) - (left.updatedAt || left.createdAt));
    sendJson(res, 200, {
      status: 'ok',
      workspace: workspaceSummary(workspace, settings.path),
      sessions,
    }, { 'Cache-Control': 'no-store' });
  }

  /**
   * GET /shengtan/sessions/{id}/messages — read-only transcript for an attached session (last 40
   * user/assistant text messages, each bounded). Raw DSH tool/system/reasoning content and
   * superseded attempts are never returned. Requires the per-device Bearer credential.
   */
  async function handleSessionMessagesRequest(req, res, sessionId, requestUrl) {
    if (req.method !== 'GET') {
      sendJson(res, 405, openAIError(new BridgeError(405, 'method_not_allowed', 'Use GET for /shengtan/sessions/{id}/messages.', 'invalid_request_error')), { Allow: 'GET' });
      return;
    }
    // R167: optional role scope is applied to the already-sanitized text messages before paging.
    const roleFilter = (requestUrl?.searchParams?.get('role') || '').trim();
    if (roleFilter !== '' && roleFilter !== 'user' && roleFilter !== 'assistant') {
      sendJson(res, 400, { status: 'error', error: { code: 'invalid_role', message: 'role 只能是 user、assistant 或省略。' } });
      return;
    }
    const registry = workspaceRegistryService();
    if (!registry || typeof registry.list !== 'function') {
      throw new BridgeError(503, 'workspace_unavailable', 'DSH 工作区服务不可用。', 'server_error');
    }
    const attached = registry.list().some((workspace) => Array.isArray(workspace.sessionIds) && workspace.sessionIds.includes(sessionId));
    if (!attached) throw new BridgeError(404, 'session_not_found', '会话不存在或不属于任何 DSH 工作区。', 'not_found_error');
    const query = sessionQueryService();
    if (!query || typeof query.readSession !== 'function') {
      throw new BridgeError(503, 'session_unavailable', 'DSH 会话读取服务不可用。', 'server_error');
    }
    let snapshot;
    try {
      snapshot = await query.readSession(sessionId);
    } catch (error) {
      logWarn(`session transcript read failed session=${sessionId} (${safeErrorCode(error)})`);
      throw new BridgeError(404, 'session_not_found', '会话记录不存在或无法读取。', 'not_found_error');
    }
    let title = '';
    try {
      const titleSnapshot = typeof query.readTitle === 'function' ? await query.readTitle(sessionId) : undefined;
      if (isRecord(titleSnapshot) && typeof titleSnapshot.title === 'string') title = titleSnapshot.title;
    } catch { /* title is best-effort */ }
    const rawEvents = Array.isArray(snapshot?.events) ? snapshot.events : [];
    const all = [];
    for (const event of rawEvents) {
      if (!isRecord(event) || !isRecord(event.data)) continue;
      let role = '';
      let text = '';
      if (event.type === 'user/message') {
        role = 'user';
        text = sanitizeTranscriptUserText(historyMessageText(event.data));
      } else if (event.type === 'assistant/message') {
        role = 'assistant';
        text = historyMessageText(event.data.message);
      } else {
        continue;
      }
      if (text === '') continue;
      all.push({ role, text: text.slice(0, 4000), time: Number.isFinite(Number(event.time)) ? Number(event.time) : 0 });
    }
    const MAX_MESSAGES = 40;
    const requestedLimit = Number.parseInt(requestUrl?.searchParams?.get('limit') || '', 10);
    const limit = Number.isFinite(requestedLimit) ? Math.max(1, Math.min(MAX_MESSAGES, requestedLimit)) : MAX_MESSAGES;
    const requestedBefore = Number.parseInt(requestUrl?.searchParams?.get('before') || '', 10);
    const scoped = roleFilter === '' ? all : all.filter((message) => message.role === roleFilter);
    const total = scoped.length;
    // R166: `before` is an exclusive index into the sanitized chronological list. Without it
    // the endpoint keeps its original newest-N behaviour; pages always stay within total.
    const end = Number.isFinite(requestedBefore) ? Math.max(0, Math.min(total, requestedBefore)) : total;
    const start = Math.max(0, end - limit);
    const messages = scoped.slice(start, end);
    const truncated = total > messages.length;
    sendJson(res, 200, {
      status: 'ok',
      sessionId,
      title: title || `会话 ${shortSessionId(sessionId)}`,
      messages,
      truncated,
      total,
      returned: messages.length,
      start,
      end,
      hasOlder: start > 0,
      hasNewer: end < total,
      filter: roleFilter === '' ? 'all' : roleFilter,
    }, { 'Cache-Control': 'no-store' });
  }

  function sessionHeaders(sessionId) {
    return {
      'X-DSH-Protocol': PROTOCOL,
      ...(typeof sessionId === 'string' && sessionId !== '' ? { 'X-DSH-Session-Id': sessionId } : {}),
    };
  }

  function sendFailure(res, error, sessionId) {
    const bridge = error instanceof BridgeError
      ? error
      : new BridgeError(500, 'internal_error', 'The bridge could not complete the request.', 'server_error');
    if (bridge.status === 499 || res.writableEnded || res.destroyed) return;
    sendJson(res, bridge.status, openAIError(bridge), {
      ...sessionHeaders(sessionId),
      ...(bridge.status === 413 || bridge.status === 503 ? { Connection: 'close' } : {}),
    });
  }

  // DNS-rebinding / browser cross-origin guard. Native F300 requests carry Host
  // 127.0.0.1:<port> and no Origin; a browser page on another origin always sends
  // Origin and/or its own Host, so both are rejected before any body is parsed.
  function guardRequest(req) {
    const hostHeader = typeof req.headers.host === 'string' ? req.headers.host.trim().toLowerCase() : '';
    const loopbackHostHeader = /^(?:127\.0\.0\.1|localhost|\[::1\])(?::\d{1,5})?$/.test(hostHeader);
    if (hostHeader === ''
      || !((config.allowLoopbackHosts && loopbackHostHeader) || config.allowedHosts.includes(hostHeader))) {
      throw new BridgeError(403, 'forbidden_host', 'The Host header is not allowed for this bridge.', 'permission_error');
    }
    const origin = req.headers.origin;
    if (origin !== undefined) {
      const normalized = typeof origin === 'string' ? origin.trim().toLowerCase() : '';
      if (!config.allowedOrigins.includes(normalized)) {
        throw new BridgeError(403, 'forbidden_origin', 'Cross-origin browser requests are not allowed.', 'permission_error');
      }
    }
  }

  // Optional per-device bearer credential. The token never appears in logs or responses.
  // /health stays unauthenticated so the F300 can probe reachability; chat completions
  // (which consume model quota and persist sessions) require it when configured.
  // The credential comes from config.authToken when set; otherwise a pairing file created by
  // the in-DSH setup wizard may carry a generated apiToken (>=24 chars), so a fresh install
  // needs no manual profile edit. The token is never logged.
  function pairingFilePath() {
    return config.pairingConfigPath !== '' ? config.pairingConfigPath : join(homedir(), '.dsh', 'shengtan', 'pairing.json');
  }

  function readPairingFileObject() {
    try {
      const parsed = JSON.parse(readFileSync(pairingFilePath(), 'utf8').replace(/^\uFEFF/, ''));
      return isRecord(parsed) ? parsed : null;
    } catch {
      return null;
    }
  }

  function effectiveAuthToken() {
    // A token in the pairing file is the active credential. Setup seeds it from authToken on
    // first run (so existing phones keep working) and can rotate it to revoke old pairings.
    const cfg = readPairingFileObject();
    const token = cfg && typeof cfg.apiToken === 'string' ? cfg.apiToken.trim() : '';
    if (token.length >= 24) return token;
    return config.authToken;
  }

  function requireBearer(req) {
    const expectedToken = effectiveAuthToken();
    if (expectedToken === '') return;
    const header = req.headers.authorization;
    const prefix = 'Bearer ';
    if (typeof header !== 'string' || !header.startsWith(prefix)) {
      throw new BridgeError(401, 'invalid_api_key', 'A valid Bearer token is required.', 'authentication_error');
    }
    const provided = Buffer.from(header.slice(prefix.length), 'utf8');
    const expected = Buffer.from(expectedToken, 'utf8');
    if (provided.length !== expected.length || !timingSafeEqual(provided, expected)) {
      throw new BridgeError(401, 'invalid_api_key', 'A valid Bearer token is required.', 'authentication_error');
    }
  }

  // -------------------------------------------------------------------------
  // DSH-side pairing UI support (GET /pairing/invite)
  // -------------------------------------------------------------------------
  function pairingCorsHeaders(req) {
    const origin = typeof req.headers.origin === 'string' ? req.headers.origin.trim() : '';
    if (origin !== '' && config.allowedOrigins.includes(origin.toLowerCase())) {
      return { 'Access-Control-Allow-Origin': origin, Vary: 'Origin' };
    }
    return {};
  }

  function pairingError(code, message, status = 503) {
    return new BridgeError(status, code, message, status === 503 ? 'server_error' : 'invalid_request_error');
  }

  function requirePairingText(cfg, key, { min = 1, max = 512, pattern = null } = {}) {
    const value = cfg[key];
    if (typeof value !== 'string' || value.trim().length < min || value.trim().length > max
      || (pattern !== null && !pattern.test(value.trim()))) {
      throw pairingError('pairing_config_invalid', `配对配置无效：${key}`);
    }
    return value.trim();
  }

  function requirePairingInt(cfg, key, min, max, fallback) {
    const value = cfg[key] === undefined ? fallback : cfg[key];
    if (!Number.isInteger(value) || value < min || value > max) {
      throw pairingError('pairing_config_invalid', `配对配置无效：${key}`);
    }
    return value;
  }

  function loadPairingConfig() {
    const pathToRead = pairingFilePath();
    let raw;
    try {
      raw = readFileSync(pathToRead, 'utf8');
    } catch {
      throw pairingError('pairing_not_configured', '尚未配置配对信息；请在「声谈配对」中完成设置，或在插件配置中设置配对配置路径。');
    }
    let cfg;
    try {
      cfg = JSON.parse(raw.replace(/^\uFEFF/, ''));
    } catch {
      throw pairingError('pairing_config_invalid', '配对配置不是有效的 JSON。');
    }
    if (!isRecord(cfg)) throw pairingError('pairing_config_invalid', '配对配置必须是 JSON 对象。');
    const agentId = requirePairingText(cfg, 'agentId', { max: 64, pattern: /^[A-Za-z0-9._-]+$/ });
    const name = requirePairingText(cfg, 'name', { max: 64 });
    const serverName = requirePairingText(cfg, 'serverName', { max: 128, pattern: /^[A-Za-z0-9._-]+$/ });
    const secretKey = requirePairingText(cfg, 'secretKey', { min: 16, max: 256 });
    const bindPort = requirePairingInt(cfg, 'bindPort', 1024, 65535);
    const fingerprint = requirePairingText(cfg, 'fingerprint', { min: 16, max: 128, pattern: /^[0-9A-Fa-f :\-]+$/ });
    const frpsAddr = requirePairingText(cfg, 'frpsAddr', { max: 255, pattern: /^[A-Za-z0-9.:-]+$/ });
    const frpsPort = requirePairingInt(cfg, 'frpsPort', 1, 65535);
    const frpsToken = requirePairingText(cfg, 'frpsToken', { min: 8, max: 256 });
    const apiBasePath = typeof cfg.apiBasePath === 'string' && cfg.apiBasePath.trim() !== '' ? cfg.apiBasePath.trim() : '/v1';
    if (!apiBasePath.startsWith('/') || apiBasePath.length > 64) throw pairingError('pairing_config_invalid', '配对配置无效：apiBasePath');
    const ttlSeconds = requirePairingInt(cfg, 'ttlSeconds', 60, 604800, 900);
    const expiresAt = Math.floor(Date.now() / 1000) + ttlSeconds;
    const fileToken = typeof cfg.apiToken === 'string' ? cfg.apiToken.trim() : '';
    const apiToken = fileToken.length >= 24 ? fileToken : config.authToken;
    if (apiToken.length < 24 || apiToken.length > 256) {
      throw pairingError('pairing_config_invalid', '配对配置无效：缺少至少 24 位的 apiToken（或桥接 authToken）。');
    }
    let workspacePath = '';
    if (typeof cfg.workspacePath === 'string' && cfg.workspacePath.trim() !== '') {
      try {
        workspacePath = expandWorkspacePath(cfg.workspacePath, 'workspacePath');
      } catch {
        throw pairingError('pairing_config_invalid', '配对配置无效：workspacePath');
      }
    }
    const fields = [
      ['v', '1'],
      ['agentId', agentId],
      ['name', name],
      ['serverName', serverName],
      ['secretKey', secretKey],
      ['bindPort', String(bindPort)],
      ['fingerprint', fingerprint],
      ['expiresAt', String(expiresAt)],
      ['apiBasePath', apiBasePath],
      ['frpsAddr', frpsAddr],
      ['frpsPort', String(frpsPort)],
      ['frpsToken', frpsToken],
      ['apiToken', apiToken],
    ];
    const uri = 'f300://pair?' + fields.map(([k, v]) => `${k}=${encodeURIComponent(v)}`).join('&');
    return {
      agentId, name, serverName, bindPort, apiBasePath,
      frpsAddr, frpsPort, fingerprint, expiresAt, ttlSeconds, uri, workspacePath,
    };
  }

  function renderQrSvg(text) {
    const qr = qrcode(0, 'M');
    qr.addData(text);
    qr.make();
    const count = qr.getModuleCount();
    const margin = 4;
    const scale = 8;
    const size = (count + margin * 2) * scale;
    let path = '';
    for (let y = 0; y < count; y++) {
      for (let x = 0; x < count; x++) {
        if (qr.isDark(y, x)) path += `M${(x + margin) * scale} ${(y + margin) * scale}h${scale}v${scale}h-${scale}z`;
      }
    }
    return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${size} ${size}" width="${size}" height="${size}" shape-rendering="crispEdges"><rect width="100%" height="100%" fill="#ffffff"/><path d="${path}" fill="#000000"/></svg>`;
  }

  function handlePairingInvite(req, res) {
    const cors = pairingCorsHeaders(req);
    try {
      if (req.method !== 'GET') {
        sendJson(res, 405, openAIError(new BridgeError(405, 'method_not_allowed', 'Use GET for /pairing/invite.', 'invalid_request_error')), { Allow: 'GET', ...cors });
        return;
      }
      const pairing = loadPairingConfig();
      const svg = renderQrSvg(pairing.uri);
      sendJson(res, 200, {
        status: 'ok',
        agentId: pairing.agentId,
        name: pairing.name,
        serverName: pairing.serverName,
        bindPort: pairing.bindPort,
        apiBasePath: pairing.apiBasePath,
        frpsAddr: pairing.frpsAddr,
        frpsPort: pairing.frpsPort,
        fingerprint: pairing.fingerprint,
        expiresAt: pairing.expiresAt,
        ttlSeconds: pairing.ttlSeconds,
        workspacePath: pairing.workspacePath || '',
        uriLength: pairing.uri.length,
        pairingUri: pairing.uri,
        qrDataUrl: 'data:image/svg+xml;base64,' + Buffer.from(svg, 'utf8').toString('base64'),
      }, cors);
    } catch (error) {
      const bridge = error instanceof BridgeError
        ? error
        : new BridgeError(500, 'pairing_failed', '配对邀请生成失败。', 'server_error');
      if (bridge.status >= 500) logWarn(`pairing request failed code=${bridge.code}`);
      sendJson(res, bridge.status, openAIError(bridge), cors);
    }
  }

  // Same-origin route on the DSH WebServer for the DSH client UI. The browser cannot (and should
  // not) call the bridge's private port directly: this route is served by DSH itself with
  // `auth: 'required'`, so the normal DSH browser cookie/Peer policy applies and there is no CORS
  // or CSP exception. Only GET is answered; secrets stay in the JSON/QR returned to the page.
  function servePairingRoute(req, res) {
    try {
      if (req.method !== 'GET') {
        res.writeHead(405, { 'Content-Type': 'application/json; charset=utf-8', Allow: 'GET', 'Cache-Control': 'no-store', 'Content-Length': '0' });
        res.end();
        return;
      }
      const pairing = loadPairingConfig();
      const svg = renderQrSvg(pairing.uri);
      sendJson(res, 200, {
        status: 'ok',
        agentId: pairing.agentId,
        name: pairing.name,
        serverName: pairing.serverName,
        bindPort: pairing.bindPort,
        apiBasePath: pairing.apiBasePath,
        frpsAddr: pairing.frpsAddr,
        frpsPort: pairing.frpsPort,
        fingerprint: pairing.fingerprint,
        expiresAt: pairing.expiresAt,
        ttlSeconds: pairing.ttlSeconds,
        workspacePath: pairing.workspacePath || '',
        uriLength: pairing.uri.length,
        qrDataUrl: 'data:image/svg+xml;base64,' + Buffer.from(svg, 'utf8').toString('base64'),
      });
    } catch (error) {
      const bridge = error instanceof BridgeError
        ? error
        : new BridgeError(500, 'pairing_failed', '配对邀请生成失败。', 'server_error');
      if (bridge.status >= 500) logWarn(`pairing route failed code=${bridge.code}`);
      sendJson(res, bridge.status, openAIError(bridge));
    }
  }

// ---------------------------------------------------------------------------
// DSH-side pairing setup (POST /shengtan/pairing/setup)
// ---------------------------------------------------------------------------

function setupOriginAllowed(req) {
  const origin = typeof req.headers.origin === 'string' ? req.headers.origin.trim() : '';
  if (origin === '') return true;
  if (config.allowedOrigins.includes(origin.toLowerCase())) return true;
  try {
    const parsed = new URL(origin);
    const host = typeof req.headers.host === 'string' ? req.headers.host.toLowerCase() : '';
    if (host !== '' && parsed.host.toLowerCase() === host) return true;
  } catch { /* malformed Origin is rejected below */ }
  return false;
}

function readWebJson(req, limit) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0;
    req.on('data', (chunk) => {
      size += chunk.length;
      if (size > limit) {
        reject(new BridgeError(413, 'payload_too_large', '配对设置请求体过大。', 'invalid_request_error'));
        try { req.destroy(); } catch { /* ignore */ }
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', () => {
      try {
        const text = Buffer.concat(chunks).toString('utf8').trim();
        const parsed = text === '' ? {} : JSON.parse(text);
        if (!isRecord(parsed)) throw new Error('not an object');
        resolve(parsed);
      } catch {
        reject(new BridgeError(400, 'pairing_setup_invalid', '配对设置请求体必须是 JSON 对象。', 'invalid_request_error'));
      }
    });
    req.on('error', () => reject(new BridgeError(400, 'pairing_setup_invalid', '无法读取配对设置请求体。', 'invalid_request_error')));
  });
}

/** Reads the frps TLS leaf certificate and returns its SHA-256 (64 uppercase hex chars). */
function probeFrpsFingerprint(host, port, timeoutMs = 6000) {
  return new Promise((resolve, reject) => {
    let settled = false;
    const socket = tls.connect({
      host, port, rejectUnauthorized: false,
      servername: /^[A-Za-z]/.test(host) && !host.includes(':') ? host : undefined,
    });
    const finish = (error, value) => {
      if (settled) return;
      settled = true;
      try { socket.destroy(); } catch { /* ignore */ }
      if (error) reject(error); else resolve(value);
    };
    socket.setTimeout(timeoutMs, () => finish(Object.assign(new Error('timeout'), { code: 'ETIMEDOUT' })));
    socket.once('secureConnect', () => {
      try {
        const cert = socket.getPeerCertificate();
        if (!cert || !cert.raw) return finish(new Error('no certificate'));
        finish(null, createHash('sha256').update(cert.raw).digest('hex').toUpperCase());
      } catch (error) { finish(error); }
    });
    socket.once('error', (error) => finish(error));
  });
}

async function servePairingSetupRoute(req, res) {
  try {
    if (req.method !== 'POST') {
      res.writeHead(405, { 'Content-Type': 'application/json; charset=utf-8', Allow: 'POST', 'Cache-Control': 'no-store', 'Content-Length': '0' });
      res.end();
      return;
    }
    if (!setupOriginAllowed(req)) {
      throw new BridgeError(403, 'forbidden_origin', 'Cross-origin pairing setup is not allowed.', 'permission_error');
    }
    const body = await readWebJson(req, 16 * 1024);
    const textField = (key, { min = 1, max = 256, pattern = null } = {}) => {
      const value = body[key];
      if (typeof value !== 'string' || value.trim().length < min || value.trim().length > max
        || (pattern !== null && !pattern.test(value.trim()))) {
        throw new BridgeError(400, 'pairing_setup_invalid', `配对设置无效：${key}`, 'invalid_request_error');
      }
      return value.trim();
    };
    const intField = (key, min, max, fallback) => {
      const raw = body[key] === undefined || body[key] === '' ? fallback : body[key];
      const value = typeof raw === 'string' ? Number(raw) : raw;
      if (!Number.isInteger(value) || value < min || value > max) {
        throw new BridgeError(400, 'pairing_setup_invalid', `配对设置无效：${key}`, 'invalid_request_error');
      }
      return value;
    };
    const agentId = textField('agentId', { max: 64, pattern: /^[A-Za-z0-9._-]+$/ });
    const name = textField('name', { max: 64 });
    const rawServerName = typeof body.serverName === 'string' ? body.serverName.trim() : '';
    const serverName = rawServerName === '' ? agentId.toLowerCase() : rawServerName;
    if (serverName.length < 1 || serverName.length > 128 || !/^[A-Za-z0-9._-]+$/.test(serverName)) {
      throw new BridgeError(400, 'pairing_setup_invalid', '配对设置无效：serverName', 'invalid_request_error');
    }
    const frpsAddr = textField('frpsAddr', { max: 255, pattern: /^[A-Za-z0-9.:-]+$/ });
    const frpsPort = intField('frpsPort', 1, 65535);
    const frpsToken = textField('frpsToken', { min: 8, max: 256 });
    const bindPort = intField('bindPort', 1024, 65535, 18102);
    const ttlSeconds = intField('ttlSeconds', 60, 604800, 604800);
    let workspacePath = '';
    if (typeof body.workspacePath === 'string' && body.workspacePath.trim() !== '') {
      try {
        workspacePath = expandWorkspacePath(body.workspacePath, 'workspacePath');
      } catch {
        throw new BridgeError(400, 'pairing_setup_invalid', '配对设置无效：workspacePath 必须是绝对路径或以 ~/ 开头。', 'invalid_request_error');
      }
      try {
        mkdirSync(workspacePath, { recursive: true });
      } catch {
        throw new BridgeError(500, 'workspace_unavailable', '无法创建声谈工作区目录；请检查路径与权限。', 'server_error');
      }
    }

    let fingerprint;
    if (typeof body.fingerprint === 'string' && body.fingerprint.trim() !== '') {
      fingerprint = body.fingerprint.trim().toUpperCase();
      if (!/^[0-9A-F]{64}$/.test(fingerprint)) {
        throw new BridgeError(400, 'pairing_setup_invalid', '配对设置无效：fingerprint 必须是 64 位十六进制 SHA-256', 'invalid_request_error');
      }
    } else {
      try {
        fingerprint = await probeFrpsFingerprint(frpsAddr, frpsPort);
      } catch (error) {
        const reason = error && typeof error.code === 'string' ? error.code : 'connect_failed';
        throw new BridgeError(502, 'frps_unreachable', `无法连接 frps 读取证书指纹（${frpsAddr}:${frpsPort}，${reason}）；请检查地址/端口，或确认 frps 已启用 TLS。`, 'server_error');
      }
    }

    const pathToWrite = pairingFilePath();
    const existing = readPairingFileObject();
    const rotateApiToken = body.rotateApiToken === true;
    const existingToken = existing && typeof existing.apiToken === 'string' && existing.apiToken.trim().length >= 24
      ? existing.apiToken.trim() : '';
    // First save on an existing profile seeds the pairing file with authToken so already-paired
    // phones keep working; an explicit rotate (or a fresh install with no authToken) generates a
    // new 64-hex token, which immediately revokes old Bearer clients.
    const apiToken = rotateApiToken
      ? randomBytes(32).toString('hex')
      : (existingToken !== '' ? existingToken : (config.authToken !== '' ? config.authToken : randomBytes(32).toString('hex')));
    const record = {
      v: 1, agentId, name, serverName,
      secretKey: randomBytes(32).toString('hex'),
      bindPort, frpsAddr, frpsPort, frpsToken, fingerprint, ttlSeconds,
      ...(workspacePath !== '' ? { workspacePath } : {}),
      apiToken,
    };
    try {
      mkdirSync(dirname(pathToWrite), { recursive: true, mode: 0o700 });
      const temp = `${pathToWrite}.${process.pid}.${Date.now()}.tmp`;
      writeFileSync(temp, `${JSON.stringify(record, null, 2)}\n`, { encoding: 'utf8', mode: 0o600 });
      try { chmodSync(temp, 0o600); } catch { /* best effort on non-POSIX */ }
      renameSync(temp, pathToWrite);
      try { chmodSync(pathToWrite, 0o600); } catch { /* best effort */ }
    } catch {
      throw new BridgeError(500, 'pairing_setup_failed', '无法写入配对配置文件；请检查配置路径权限。', 'server_error');
    }
    const expiresAt = Math.floor(Date.now() / 1000) + ttlSeconds;
    logInfo(`pairing setup saved agent=${agentId} frps=${frpsAddr}:${frpsPort} auth=${config.authToken !== '' && !rotateApiToken ? 'profile' : 'pairing-file'} rotated=${rotateApiToken}`);
    try { syncManagedFrpc(); } catch (error) { logWarn(`managed frpc sync failed code=${safeErrorCode(error)}`); }
    try { await prepareWorkspace(); } catch (error) { logWarn(`workspace preparation after pairing setup failed code=${safeErrorCode(error)}`); }
    sendJson(res, 200, {
      status: 'ok', agentId, name, serverName, bindPort, frpsAddr, frpsPort, fingerprint, expiresAt, ttlSeconds,
      workspacePath,
      authMode: config.authToken !== '' && !rotateApiToken ? 'profile' : 'pairing-file',
      tokenRotated: rotateApiToken,
    }, { 'Cache-Control': 'no-store' });
  } catch (error) {
    const bridge = error instanceof BridgeError
      ? error
      : new BridgeError(500, 'pairing_setup_failed', '保存配对设置失败。', 'server_error');
    if (bridge.status >= 500) logWarn(`pairing setup failed code=${bridge.code}`);
    sendJson(res, bridge.status, openAIError(bridge), { 'Cache-Control': 'no-store' });
  }
}

async function runCompletion(prompt, entry, res, options = {}) {
    const { selection } = resolveSelection();
    const freshSessionId = `session-${randomUUID()}`;
    const requestedSessionId = normalizeSessionId(options.requestedSessionId);
    const workspaceId = normalizeWorkspaceId(options.workspaceId);
    const aborter = entry.aborter;
    let timer;
    let resumed = false;

    try {
    let handle;
    let ownsHandle = false;
    let waitLiveIdle = false;
      // Voice turns are plain conversation by default. A scoped, documented ToolRestriction
      // removes every inherited Host tool from this Agent only; it does not change other
      // sessions or the global registry.
      const restrictTools = config.allowHostTools ? undefined : (agentCtx) => {
        agentCtx.tools.restrict({ allow: [] });
      };
      // Sticky F300 conversation -> one DSH session: resume the existing session and send only
      // the new user message (DSH already owns the prior turns). If resume fails (deleted/corrupt
      // session, older runtime), fall back to a fresh session using the bounded prompt and tell
      // the client to replace its stored session id.
      if (requestedSessionId !== '') {
        // A session opened by the desktop is already live in this Host and cannot be resumed a
        // second time (the registry permits one entry per id). Attach to that exact live Agent
        // instead of treating "already live" as failure and silently starting another session.
        // We do not own this Agent, so it must never be disposed by this HTTP turn.
        const live = liveAgentFor(requestedSessionId);
        if (live !== undefined) {
          handle = { agent: live };
          resumed = true;
          ownsHandle = false;
          waitLiveIdle = true;
          logInfo(`session attached live id=${requestedSessionId}`);
        } else if (typeof ctx.agents.resume === 'function') {
          try {
            const resumeOptions = {
              resumeSessionId: requestedSessionId,
              agentOptions: { ...selection },
              signal: aborter.signal,
            };
            if (restrictTools !== undefined) resumeOptions.setup = restrictTools;
            handle = await ctx.agents.resume(resumeOptions);
            ownsHandle = true;
            resumed = true;
            logInfo(`session resumed id=${handle.agent.id}`);
          } catch (error) {
            if (entry.abortKind !== null) throw abortKindToError(entry.abortKind);
            logWarn(`session resume failed requested=${requestedSessionId} (${safeErrorCode(error)}); starting a new session`);
          }
        }
      }
      if (!resumed) {
        let workspace;
        try {
          workspace = await prepareWorkspace(workspaceId);
        } catch (error) {
          if (entry.abortKind !== null) throw abortKindToError(entry.abortKind);
          throw error;
        }
        try {
          const createOptions = {
            sessionId: freshSessionId,
            meta: { cwd: workspace.path },
            agentOptions: { ...selection },
            signal: aborter.signal,
          };
          if (restrictTools !== undefined) createOptions.setup = restrictTools;
          handle = await ctx.agents.create(createOptions);
          ownsHandle = true;
        } catch (error) {
          if (entry.abortKind !== null) throw abortKindToError(entry.abortKind);
          logWarn(`agent creation failed (${safeErrorCode(error)})`);
          throw new BridgeError(503, 'runtime_unavailable', 'DSH could not start an agent session.', 'server_error');
        }
        if (workspace.workspace && typeof workspace.workspace.attachSession === 'function') {
          try {
            await workspace.workspace.attachSession(handle.agent.id);
          } catch (error) {
            logWarn(`workspace attach failed session=${handle.agent.id} (${safeErrorCode(error)})`);
          }
        }
      }
      if (waitLiveIdle) {
        // DSH accepts followup() while a desktop turn is still running, but the bridge cannot
        // observe a completed queued turn reliably by sampling readEvents at the first idle edge:
        // the current turn may end before the queued followup has actually started. Wait until
        // the live Agent is idle before capturing baseline/followup. Until then entry.agent stays
        // undefined, so cancelling this F300 waiter cannot cancel the unrelated desktop turn.
        if (config.timeoutMs > 0) {
          timer = setTimeout(() => entry.abort('timeout'), config.timeoutMs);
          timer.unref?.();
        }
        try {
          await waitForIdle(handle.agent, aborter.signal);
        } catch (error) {
          if (entry.abortKind !== null) throw abortKindToError(entry.abortKind);
          logWarn(`live session idle wait failed (${safeErrorCode(error)})`);
          throw new BridgeError(500, 'session_wait_failed', 'The bridge could not wait for the selected live DSH session to become idle.', 'server_error');
        }
        if (entry.abortKind !== null) throw abortKindToError(entry.abortKind);
        logInfo(`session live idle ready id=${requestedSessionId}`);
      }
      entry.handle = ownsHandle ? handle : undefined;
      entry.agent = handle.agent;
      entry.sessionId = handle.agent.id;
      entry.resumed = resumed;
      let baselineEvents = 0;
      if (resumed) {
        try {
          const prior = await handle.agent.session.readEvents();
          baselineEvents = Array.isArray(prior) ? prior.length : 0;
        } catch {
          baselineEvents = 0;
        }
      }
      if (entry.progressTurnId && entry.progress === undefined) {
        entry.progress = startProgressPoller(entry.progressTurnId, entry, handle, baselineEvents, entry.progressStartedAt || Date.now(), () => closing);
      }

      if (entry.abortKind !== null) throw abortKindToError(entry.abortKind);

      if (config.timeoutMs > 0 && timer === undefined) {
        timer = setTimeout(() => entry.abort('timeout'), config.timeoutMs);
        timer.unref?.();
      }

      // Exact identified UserMessage shape accepted by ReactLoopAgent.followup:
      // createUserMessage() normally supplies `id` and `role`; this plugin is
      // dependency-free, so it supplies the same public message fields itself.
      const userMessage = {
        id: randomUUID(),
        role: 'user',
        // A resumed DSH session already owns its prior turns, so submit only the new user text.
        // A fresh/fallback session receives the configured context prompt (bounded or last_user).
        content: [{ type: 'text', text: resumed ? (options.resumePrompt ?? prompt) : prompt }],
        source: { kind: 'user' },
      };
      try {
        handle.agent.followup(userMessage);
      } catch (error) {
        if (entry.abortKind !== null) throw abortKindToError(entry.abortKind);
        logWarn(`followup failed (${safeErrorCode(error)})`);
        throw new BridgeError(500, 'session_drive_failed', 'DSH could not submit the prompt to the agent session.', 'server_error');
      }

      try {
        await waitForIdle(handle.agent, aborter.signal);
      } catch (error) {
        if (entry.abortKind !== null) throw abortKindToError(entry.abortKind);
        logWarn(`agent idle wait failed (${safeErrorCode(error)})`);
        throw new BridgeError(500, 'session_wait_failed', 'The bridge could not observe completion of the DSH session.', 'server_error');
      }
      if (timer !== undefined) {
        clearTimeout(timer);
        timer = undefined;
      }
      if (entry.abortKind !== null) throw abortKindToError(entry.abortKind);

      let events;
      try {
        events = await handle.agent.session.readEvents();
      } catch (error) {
        logWarn(`session read failed (${safeErrorCode(error)})`);
        throw new BridgeError(500, 'session_read_failed', 'The bridge could not read the DSH session result.', 'server_error');
      }
      if (entry.abortKind !== null) throw abortKindToError(entry.abortKind);

      const activeSessionId = entry.sessionId;
      // For a resumed session readEvents() includes the whole persisted history. Only the events
      // committed for this turn may contribute reply text, terminal reason or usage accounting.
      const currentEvents = baselineEvents > 0 && Array.isArray(events) ? events.slice(baselineEvents) : events;
      const result = analyzeEvents(currentEvents);
      const reason = result.terminalReason;
      if (!isRecord(reason) || typeof reason.kind !== 'string') {
        throw new BridgeError(502, 'missing_turn_end', 'The DSH session ended without a terminal turn outcome.', 'upstream_error');
      }
      if (reason.kind === 'error') {
        logWarn(`model request failed session=${activeSessionId} (${isRecord(reason.error) ? String(reason.error.code ?? 'unknown') : 'unknown'})`);
        throw upstreamFailure(reason.error);
      }
      if (reason.kind !== 'completed' && reason.kind !== 'max-tokens') {
        throw new BridgeError(
          502,
          'turn_not_completed',
          `The DSH session turn did not complete (${reason.kind}).`,
          'upstream_error',
        );
      }
      if (result.text === '') {
        throw new BridgeError(502, 'empty_assistant_reply', 'The DSH session completed without non-blank assistant text.', 'upstream_error');
      }

      const actualProvider = result.provider ?? selection.provider;
      const actualModel = result.model ?? selection.model;
      const envelope = buildA2uiEnvelope(result.text, {
        provider: actualProvider,
        model: actualModel,
        sessionId: activeSessionId,
      });
      const response = {
        id: `chatcmpl-${randomUUID()}`,
        object: 'chat.completion',
        created: Math.floor(Date.now() / 1000),
        model: actualModel || MODEL_ALIAS,
        choices: [{
          index: 0,
          message: { role: 'assistant', content: JSON.stringify(envelope) },
          finish_reason: reason.kind === 'max-tokens' ? 'length' : 'stop',
        }],
        ...(result.usage === undefined ? {} : { usage: result.usage }),
      };
      const resetHeader = requestedSessionId !== '' && !resumed ? { 'X-F300-Session-Reset': '1' } : {};
      const sent = sendJson(res, 200, response, { ...sessionHeaders(activeSessionId), ...resetHeader });
      entry.progress?.finish('done', currentEvents);
      logInfo(`completed session=${activeSessionId} resumed=${resumed} model=${actualProvider}/${actualModel} sent=${sent}`);
      return { status: 200, sessionId: activeSessionId };
    } finally {
      if (timer !== undefined) clearTimeout(timer);
    }
  }

  async function handleChat(req, res) {
    let entry;
    try {
      if (closing) {
        throw new BridgeError(503, 'bridge_stopping', 'The DSH A2UI bridge is stopping.', 'server_error');
      }
      let body;
      try {
        body = await readJsonBody(req, config.maxBodyBytes);
      } catch (error) {
        if (error instanceof BridgeError && error.status === 413) req.resume();
        throw error;
      }
      const requestedSessionId = normalizeSessionId(req.headers['x-f300-session-id']);
      const workspaceId = normalizeWorkspaceId(req.headers['x-f300-workspace-id']);
      const lastUserPrompt = extractPrompt(body, 'last_user');
      const freshPrompt = config.conversationContext === 'last_user' ? lastUserPrompt : extractPrompt(body, config.conversationContext);
      if (closing) {
        throw new BridgeError(503, 'bridge_stopping', 'The DSH A2UI bridge is stopping.', 'server_error');
      }
      if (active.size >= config.maxConcurrent) {
        throw new BridgeError(429, 'too_many_concurrent_requests', 'The bridge is handling too many concurrent requests.', 'rate_limit_error');
      }

      const done = deferred();
      entry = {
        abortKind: null,
        aborter: new AbortController(),
        agent: undefined,
        handle: undefined,
        sessionId: undefined,
        done,
        progressTurnId: normalizeTurnId(req.headers['x-f300-turn-id']),
        progressStartedAt: Date.now(),
        progress: undefined,
      };
      entry.abort = (kind) => {
        if (entry.abortKind !== null) return;
        entry.abortKind = kind;
        try { entry.aborter.abort(new Error(`a2ui-bridge ${kind}`)); } catch { /* already aborted */ }
        if (entry.agent !== undefined && typeof entry.agent.cancel === 'function') {
          try {
            entry.agent.cancel({ kind: 'hook', reason: `a2ui-bridge ${kind}` });
          } catch (error) {
            logWarn(`agent cancel failed session=${entry.sessionId ?? 'unknown'} (${safeErrorCode(error)})`);
          }
        }
      };
      active.add(entry);
      const onClose = () => {
        if (!res.writableEnded) entry.abort('client_closed');
      };
      res.once('close', onClose);

      await runCompletion(freshPrompt, entry, res, {
        requestedSessionId,
        workspaceId,
        resumePrompt: lastUserPrompt,
      });
    } catch (error) {
      if (entry !== undefined && entry.abortKind !== null) {
        const mapped = abortKindToError(entry.abortKind);
        if (entry.abortKind !== 'client_closed') {
          logWarn(`request aborted session=${entry.sessionId ?? 'none'} reason=${entry.abortKind}`);
        }
        sendFailure(res, mapped, entry.sessionId);
      } else if (error instanceof BridgeError) {
        if (error.status >= 500) logWarn(`request failed status=${error.status} code=${error.code}`);
        sendFailure(res, error, entry?.sessionId);
      } else {
        logWarn(`internal error code=${safeErrorCode(error)}`);
        sendFailure(res, error, entry?.sessionId);
      }
    } finally {
      if (entry !== undefined) {
        const handle = entry.handle;
        // Persist the session log before releasing its live writer. AgentHandle.dispose
        // cancels any remaining activity, waits for quiescence, and closes session data.
        if (handle !== undefined) {
          try {
            await handle.dispose();
          } catch (error) {
            logWarn(`agent dispose failed session=${entry.sessionId ?? 'unknown'} (${safeErrorCode(error)})`);
          }
        }
        active.delete(entry);
        entry.progress?.finish(entry.abortKind !== null ? 'cancelled' : 'error', []);
        entry.done.resolve();
      }
    }
  }

  async function handleRequest(req, res) {
    try {
      guardRequest(req);
      let pathname;
      let requestUrl;
      try {
        requestUrl = new URL(req.url ?? '/', 'http://a2ui-bridge.invalid');
        pathname = requestUrl.pathname;
      } catch {
        sendJson(res, 400, openAIError(invalidRequest('invalid_url', 'The request URL is not valid.')));
        return;
      }
      if (req.method === 'GET' && pathname === '/health') {
        if (closing) {
          sendJson(res, 503, openAIError(new BridgeError(503, 'bridge_stopping', 'The DSH A2UI bridge is stopping.', 'server_error')));
          return;
        }
        let model = null;
        try {
          const selected = resolveSelection();
          model = modelInfo(selected.selection, selected.source);
        } catch {
          model = { id: MODEL_ALIAS, available: false };
        }
        sendJson(res, 200, {
          status: 'ok',
          protocol: PROTOCOL,
          plugin: PLUGIN_NAME,
          version: PLUGIN_VERSION,
          model,
          workspace: workspaceHealthInfo(),
        });
        return;
      }
      if (req.method === 'GET' && pathname === '/v1/models') {
        const created = Math.floor(Date.now() / 1000);
        const data = [{ id: MODEL_ALIAS, object: 'model', created, owned_by: 'dsh' }];
        try {
          const { selection } = resolveSelection();
          if (selection.model !== MODEL_ALIAS) {
            data.push({
              id: selection.model,
              object: 'model',
              created,
              owned_by: selection.provider,
            });
          }
        } catch { /* the stable alias remains listed even without a default model */ }
        sendJson(res, 200, { object: 'list', data });
        return;
      }
      if (pathname === '/pairing/invite') {
        handlePairingInvite(req, res);
        return;
      }
      if (pathname === '/shengtan/workspaces') {
        requireBearer(req);
        await handleWorkspacesRequest(req, res);
        return;
      }
      const sessionMessagesMatch = /^\/shengtan\/sessions\/(session-[0-9a-fA-F-]{8,80})\/messages$/.exec(pathname);
      if (sessionMessagesMatch !== null) {
        requireBearer(req);
        await handleSessionMessagesRequest(req, res, sessionMessagesMatch[1], requestUrl);
        return;
      }
      if (pathname === '/shengtan/sessions') {
        requireBearer(req);
        await handleSessionsRequest(req, res, requestUrl);
        return;
      }
      if (pathname === '/shengtan/progress') {
        if (req.method !== 'GET') {
          sendJson(res, 405, openAIError(new BridgeError(405, 'method_not_allowed', 'Use GET for /shengtan/progress.', 'invalid_request_error')), { Allow: 'GET' });
          return;
        }
        requireBearer(req);
        const turnId = normalizeTurnId(requestUrl.searchParams.get('turnId') || '');
        progressCleanup(Date.now());
        const item = turnId !== '' ? progressTurns.get(turnId) : undefined;
        sendJson(res, 200, { status: 'ok', turn: item ?? null }, { 'Cache-Control': 'no-store' });
        return;
      }
      if (pathname === '/shengtan/goal') {
        await handleGoalRequest(req, res, requestUrl);
        return;
      }
      if (pathname === '/shengtan/team') {
        await handleTeamRequest(req, res, requestUrl);
        return;
      }
      if (pathname === '/shengtan/context') {
        await handleContextRequest(req, res, requestUrl);
        return;
      }
      if (pathname === '/shengtan/compact') {
        await handleCompactRequest(req, res);
        return;
      }
      if (pathname === '/shengtan/permissions') {
        await handlePermissionsRequest(req, res, requestUrl);
        return;
      }
      if (pathname === '/shengtan/permission') {
        await handlePermissionRequest(req, res);
        return;
      }
      if (pathname === '/shengtan/attachments') {
        handleAttachmentListRequest(req, res, requestUrl);
        return;
      }
      const attachmentDownloadMatch = /^\/shengtan\/attachments\/([^/]+)$/.exec(pathname);
      if (attachmentDownloadMatch !== null) {
        handleAttachmentDownloadRequest(req, res, attachmentDownloadMatch[1]);
        return;
      }
      if (pathname === '/shengtan/storage' && req.method === 'GET') {
        requireBearer(req);
        sendJson(res, 200, {
          status: 'ok',
          host: { attachments: hostAttachmentStats(), readOnly: true, note: 'DSH 主机附件库由主机 DSH 管理；此接口仅只读统计，供声谈存储管理展示，不删除主机附件。' },
        }, { 'Cache-Control': 'no-store' });
        return;
      }
      if (pathname === '/shengtan/models') {
        requireBearer(req);
        await handleModelsRequest(req, res);
        return;
      }
      if (pathname === '/shengtan/model') {
        await handleModelRequest(req, res);
        return;
      }
      if (pathname === '/shengtan/session-model') {
        await handleSessionModelRequest(req, res, requestUrl);
        return;
      }
      if (pathname === '/shengtan/approvals') {
        handleApprovalListRequest(req, res, requestUrl);
        return;
      }
      if (pathname === '/shengtan/approval') {
        await handleApprovalDecisionRequest(req, res);
        return;
      }
      if (pathname === '/shengtan/official/prompt') {
        await handleOfficialPromptRequest(req, res);
        return;
      }
      if (pathname === '/shengtan/official/events') {
        await handleOfficialEventsRequest(req, res, requestUrl);
        return;
      }
      if (pathname === '/v1/chat/completions') {
        if (req.method !== 'POST') {
          sendJson(res, 405, openAIError(new BridgeError(405, 'method_not_allowed', 'Use POST for /v1/chat/completions.', 'invalid_request_error')), { Allow: 'POST' });
          return;
        }
        requireBearer(req);
        await handleChat(req, res);
        return;
      }
      if (pathname === '/health' || pathname === '/v1/models') {
        sendJson(res, 405, openAIError(new BridgeError(405, 'method_not_allowed', 'Use GET for this endpoint.', 'invalid_request_error')), { Allow: 'GET' });
        return;
      }
      sendJson(res, 404, openAIError(new BridgeError(404, 'not_found', 'No such bridge endpoint.', 'not_found_error')));
    } catch (error) {
      if (error instanceof BridgeError) {
        sendFailure(res, error);
        return;
      }
      logWarn(`unhandled request error (${safeErrorCode(error)})`);
      if (!res.headersSent) {
        sendJson(res, 500, openAIError(new BridgeError(500, 'internal_error', 'The bridge could not complete the request.', 'server_error')));
      } else if (!res.writableEnded && !res.destroyed) {
        try { res.end(); } catch { /* connection already gone */ }
      }
    }
  }

  const server = http.createServer((req, res) => {
    // Every request runs inside this guard so a plugin bug cannot become an
    // unhandled rejection in the DSH Host process.
    res.on('error', () => { /* client socket errors are not Host errors */ });
    handleRequest(req, res).catch((error) => {
      logWarn(`request handler rejected (${safeErrorCode(error)})`);
      try {
        if (!res.headersSent) {
          sendJson(res, 500, openAIError(new BridgeError(500, 'internal_error', 'The bridge could not complete the request.', 'server_error')));
        } else if (!res.writableEnded && !res.destroyed) {
          res.end();
        }
      } catch { /* ignore a dead socket */ }
    });
  });
  server.on('clientError', (_error, socket) => {
    try {
      if (socket.writable) socket.end('HTTP/1.1 400 Bad Request\r\nConnection: close\r\nContent-Length: 0\r\n\r\n');
    } catch { /* ignore a dead socket */ }
  });
  // Bound slow/abandoned HTTP exchanges slightly above the model timeout.
  // With the default timeoutMs=0 there is no forced request deadline; an explicit operator cap
  // still bounds slow/abandoned exchanges. Headers always keep a short 60 s guard.
  server.requestTimeout = config.timeoutMs > 0 ? config.timeoutMs + 10_000 : 0;
  server.headersTimeout = config.timeoutMs > 0 ? Math.min(60_000, config.timeoutMs + 5_000) : 60_000;
  server.keepAliveTimeout = 5_000;

  await new Promise((resolve, reject) => {
    const onError = (error) => {
      server.removeListener('listening', onListening);
      reject(new Error(`${PLUGIN_NAME}: cannot listen on ${config.host}:${config.port} (${safeErrorCode(error)})`));
    };
    const onListening = () => {
      server.removeListener('error', onError);
      resolve();
    };
    server.once('error', onError);
    server.once('listening', onListening);
    try {
      server.listen(config.port, config.host);
    } catch (error) {
      server.removeListener('error', onError);
      reject(error);
    }
  });
  server.on('error', (error) => logWarn(`HTTP server error (${safeErrorCode(error)})`));

  // ---------------------------------------------------------------------------
  // Optional managed Agent-side frpc (config.frpcBinaryPath; default off)
  // ---------------------------------------------------------------------------
  let managedFrpc = null;
  let managedFrpcConfigText = '';
  let frpcRestartTimer = null;
  let frpcStopping = true;
  const FRPC_RESTART_MS = 3000;

  function managedFrpcConfigPath() {
    const base = pairingFilePath();
    return /\.json$/i.test(base) ? base.replace(/\.json$/i, '.frpc.toml') : `${base}.frpc.toml`;
  }

  function validManagedFrpcRecord(record) {
    return isRecord(record)
      && typeof record.frpsAddr === 'string' && record.frpsAddr.trim() !== ''
      && Number.isInteger(record.frpsPort) && record.frpsPort >= 1 && record.frpsPort <= 65535
      && typeof record.frpsToken === 'string' && record.frpsToken.trim() !== ''
      && typeof record.serverName === 'string' && record.serverName.trim() !== ''
      && typeof record.secretKey === 'string' && record.secretKey.trim() !== '';
  }

  function renderManagedFrpcConfig(record) {
    return [
      '# Generated by dsh-shengtan-a2ui-bridge from the pairing credentials. Contains secrets; keep private.',
      `serverAddr = ${JSON.stringify(record.frpsAddr.trim())}`,
      `serverPort = ${record.frpsPort}`,
      'auth.method = "token"',
      `auth.token = ${JSON.stringify(record.frpsToken.trim())}`,
      'transport.tls.enable = true',
      'loginFailExit = false',
      'log.to = "console"',
      'log.level = "info"',
      '',
      '[[proxies]]',
      `name = ${JSON.stringify(record.serverName.trim())}`,
      'type = "stcp"',
      `secretKey = ${JSON.stringify(record.secretKey.trim())}`,
      'localIP = "127.0.0.1"',
      `localPort = ${config.port}`,
      '',
    ].join('\n');
  }

  function stopManagedFrpc() {
    frpcStopping = true;
    if (frpcRestartTimer) {
      clearTimeout(frpcRestartTimer);
      frpcRestartTimer = null;
    }
    const child = managedFrpc;
    managedFrpc = null;
    if (child && child.exitCode === null) {
      try { child.kill(); } catch { /* already gone */ }
    }
  }

  function scheduleManagedFrpcRestart(cfgPath, record) {
    if (frpcRestartTimer || frpcStopping) return;
    frpcRestartTimer = setTimeout(() => {
      frpcRestartTimer = null;
      if (frpcStopping || config.frpcBinaryPath === '' || !existsSync(config.frpcBinaryPath)) return;
      try {
        startManagedFrpc(cfgPath, record);
      } catch (error) {
        logWarn(`managed frpc restart failed code=${safeErrorCode(error)}`);
      }
    }, FRPC_RESTART_MS);
    frpcRestartTimer.unref?.();
  }

  function startManagedFrpc(cfgPath, record) {
    frpcStopping = false;
    let child;
    try {
      child = spawn(config.frpcBinaryPath, ['-c', cfgPath], { stdio: ['ignore', 'pipe', 'pipe'], windowsHide: true });
    } catch (error) {
      logWarn(`managed frpc spawn failed code=${safeErrorCode(error)}`);
      scheduleManagedFrpcRestart(cfgPath, record);
      return;
    }
    managedFrpc = child;
    let tail = '';
    let loggedIn = false;
    const inspect = () => {
      if (loggedIn || !/login to server success/i.test(tail)) return;
      loggedIn = true;
      logInfo(`managed frpc logged in proxy=${record.serverName}`);
    };
    child.stdout?.on('data', (chunk) => { tail = (tail + String(chunk)).slice(-4000); inspect(); });
    child.stderr?.on('data', (chunk) => { tail = (tail + String(chunk)).slice(-4000); inspect(); });
    child.once('error', (error) => {
      if (child === managedFrpc) logWarn(`managed frpc error code=${safeErrorCode(error)}`);
    });
    child.once('exit', (code, signal) => {
      if (child !== managedFrpc) return;
      managedFrpc = null;
      if (frpcStopping) return;
      logWarn(`managed frpc exited code=${code ?? 'null'} signal=${signal ?? 'none'}; restarting in ${FRPC_RESTART_MS}ms`);
      scheduleManagedFrpcRestart(cfgPath, record);
    });
    logInfo(`managed frpc started pid=${child.pid ?? 'pending'} proxy=${record.serverName}`);
  }

  /** Writes the generated frpc config and starts/restarts/stops the child to match it. */
  function syncManagedFrpc() {
    if (config.frpcBinaryPath === '') {
      stopManagedFrpc();
      managedFrpcConfigText = '';
      return;
    }
    const record = readPairingFileObject();
    if (!validManagedFrpcRecord(record)) {
      stopManagedFrpc();
      managedFrpcConfigText = '';
      logWarn('managed frpc skipped: pairing credentials missing or invalid');
      return;
    }
    const text = renderManagedFrpcConfig(record);
    if (managedFrpc && managedFrpc.exitCode === null && text === managedFrpcConfigText) return;
    const cfgPath = managedFrpcConfigPath();
    try {
      mkdirSync(dirname(cfgPath), { recursive: true, mode: 0o700 });
      writeFileSync(cfgPath, text, { encoding: 'utf8', mode: 0o600 });
      try { chmodSync(cfgPath, 0o600); } catch { /* best effort */ }
    } catch (error) {
      logWarn(`managed frpc config write failed code=${safeErrorCode(error)}`);
      return;
    }
    stopManagedFrpc();
    managedFrpcConfigText = text;
    if (!existsSync(config.frpcBinaryPath)) {
      logWarn('managed frpc skipped: frpcBinaryPath does not exist');
      return;
    }
    startManagedFrpc(cfgPath, record);
  }

  function stop() {
    if (stopPromise !== undefined) return stopPromise;
    closing = true;
    stopPromise = (async () => {
      stopManagedFrpc();
      for (const entry of [...active]) entry.abort('disposed');
      const closed = new Promise((resolve) => {
        try { server.close(() => resolve()); } catch { resolve(); }
      });
      try { server.closeIdleConnections?.(); } catch { /* best effort */ }
      const drained = Promise.allSettled([...active].map((entry) => entry.done.promise));
      let graceTimer;
      const grace = new Promise((resolve) => {
        graceTimer = setTimeout(() => resolve('grace-expired'), 15_000);
        graceTimer.unref?.();
      });
      const result = await Promise.race([drained.then(() => 'drained'), grace]);
      clearTimeout(graceTimer);
      if (result !== 'drained') {
        logWarn(`shutdown grace expired with ${active.size} request(s) still draining`);
      }
      try { server.closeAllConnections?.(); } catch { /* best effort */ }
      let closeTimer;
      await Promise.race([closed, new Promise((resolve) => {
        closeTimer = setTimeout(resolve, 1000);
        closeTimer.unref?.();
      })]);
      clearTimeout(closeTimer);
      logInfo('stopped');
    })();
    return stopPromise;
  }

  try {
    ctx.effect(() => () => stop(), `${PLUGIN_NAME}.http-server()`);
    ctx.effect(() => () => { approvalRelay.abort.abort(); approvalRelay.pending.clear(); approvalRelay.answering.clear() }, `${PLUGIN_NAME}.approval-relay()`);
    if (typeof ctx.inject === 'function') {
      ctx.inject(['connection', 'typertGateway'], (scope) => {
        try {
          approvalRelay.peer = scope.connection.createPeer({ principal: { kind: 'owner' }, interactions: 'answer' })
          approvalRelay.gateway = scope.typertGateway
        } catch (error) {
          approvalRelay.lastError = `peer_failed:${boundedText(error?.message).slice(0, 120)}`
          logWarn(`approval gateway peer creation failed code=${safeErrorCode(error)}`)
        }
        void runApprovalGatewaySubscription(scope)
      })
    }
  } catch (error) {
    closing = true;
    try { server.closeAllConnections?.(); server.close(); } catch { /* ignore */ }
    throw error;
  }

  if (typeof ctx.inject === 'function') {
    try {
      ctx.inject(['webServer'], (scope) => {
        scope.effect(() => scope.webServer.register({
          kind: 'exact',
          path: '/shengtan/pairing/invite',
          auth: 'required',
          handler: servePairingRoute,
        }), `${PLUGIN_NAME}.pairing-route()`);
        scope.effect(() => scope.webServer.register({
          kind: 'exact',
          path: '/shengtan/pairing/setup',
          auth: 'required',
          handler: servePairingSetupRoute,
        }), `${PLUGIN_NAME}.pairing-setup-route()`);
      });
    } catch (error) {
      logWarn(`DSH same-origin pairing route unavailable (${safeErrorCode(error)})`);
    }
  }

  try {
    syncManagedFrpc();
  } catch (error) {
    logWarn(`managed frpc startup skipped code=${safeErrorCode(error)}`);
  }

  const address = server.address();
  const actualPort = isRecord(address) && typeof address.port === 'number' ? address.port : config.port;
  const shownHost = config.host.includes(':') && !config.host.startsWith('[') ? `[${config.host}]` : config.host;
  let selectedSummary = 'unavailable';
  try {
    const selected = resolveSelection();
    selectedSummary = `${selected.selection.provider}/${selected.selection.model} (${selected.source})`;
  } catch { /* health reports availability; startup still listens */ }
  logInfo(`listening on http://${shownHost}:${actualPort} protocol=${PROTOCOL} model=${selectedSummary}`);
}
