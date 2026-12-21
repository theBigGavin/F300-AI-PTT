// Development/evidence-only: summarize one persisted v4 JSONL (zstd) DSH session log.
// Usage: run-electron.ps1 inspect-session.cjs <session-id> [--tools] [--evidence <output-file>]
// Never prints system prompts, reasoning text, provider replay state, or credentials.
'use strict';
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const zlib = require('node:zlib');

const argv = process.argv.slice(2);
const id = argv[0];
const showTools = argv.includes('--tools');
const quiet = argv.includes('--quiet');
const evidenceAt = argv.indexOf('--evidence');
const evidenceFile = evidenceAt >= 0 ? argv[evidenceAt + 1] : undefined;
if (!id || id.includes('/') || id.includes('\\') || id.includes('..')) {
  console.error('usage: inspect-session.cjs <session-id> [--tools] [--evidence <output-file>]');
  process.exit(2);
}
const root = path.join(os.homedir(), '.dsh', 'sessions');
const candidates = [];
for (const project of fs.readdirSync(root)) {
  const dir = path.join(root, project, id);
  if (!fs.existsSync(dir)) continue;
  for (const name of fs.readdirSync(dir)) {
    if (name.endsWith('.zstd') || name.endsWith('.jsonl')) candidates.push({ project, file: path.join(dir, name), name });
  }
}
if (candidates.length === 0) {
  const missing = { sessionId: id, found: false, searchedRoot: root };
  if (evidenceFile) fs.writeFileSync(evidenceFile, JSON.stringify(missing, null, 2) + '\n');
  console.log(JSON.stringify(missing));
  process.exit(1);
}
const summaries = [];
for (const candidate of candidates) {
  const { file, name, project } = candidate;
  const raw = fs.readFileSync(file);
  const stat = fs.statSync(file);
  const summary = {
    sessionId: id,
    found: true,
    storageRoot: root,
    projectDirectory: project,
    relativeFile: path.join(project, id, name),
    bytes: stat.size,
    modified: stat.mtime.toISOString(),
  };
  let text;
  try {
    text = name.endsWith('.zstd') ? zlib.zstdDecompressSync(raw).toString('utf8') : raw.toString('utf8');
  } catch (error) {
    summaries.push({ ...summary, decodeError: String(error.message) });
    continue;
  }
  const rows = text.split(/\r?\n/).filter(Boolean);
  const counts = {};
  const events = [];
  let finalAssistantText = '';
  let finalSource;
  for (let lineNo = 0; lineNo < rows.length; lineNo++) {
    let row;
    try { row = JSON.parse(rows[lineNo]); } catch { summary.unparsedLines = (summary.unparsedLines ?? 0) + 1; continue; }
    if (row.header) { summary.header = { version: row.header.version, id: row.header.id, createdAt: row.header.createdAt, cwd: row.header.cwd ?? null }; continue; }
    const type = row.event?.type ?? row.type ?? (typeof row.seq === 'number' ? 'unknown-envelope' : Object.keys(row)[0]);
    counts[type] = (counts[type] ?? 0) + 1;
    const ev = row.event ?? row.data ?? row;
    if (type === 'assistant/message' && ev.message) {
      const blocks = Array.isArray(ev.message.content) ? ev.message.content : [];
      const joined = blocks.filter((b) => b && b.type === 'text' && typeof b.text === 'string').map((b) => b.text).join('').trim();
      const source = { provider: ev.message.source?.provider, model: ev.message.source?.model };
      events.push({ type, seq: row.seq, blockTypes: blocks.map((b) => b.type), hasNonBlankText: joined !== '', provider: source.provider, model: source.model, usage: ev.usage ?? null });
      if (joined !== '') { finalAssistantText = joined; finalSource = source; }
    } else if (type === 'turn/end') {
      events.push({ type, seq: row.seq, turn: ev.turn, reason: ev.reason });
    } else if (type === 'user/message') {
      events.push({ type, seq: row.seq, role: ev.role, sourceKind: ev.source?.kind ?? null, textLength: Array.isArray(ev.content) ? ev.content.reduce((n, b) => n + (typeof b?.text === 'string' ? b.text.length : 0), 0) : 0 });
    } else if (type === 'tool/call' && showTools) {
      events.push({ type, seq: row.seq, tool: ev.name, argsPreview: typeof ev.arguments === 'string' ? ev.arguments.slice(0, 140) : undefined });
    }
  }
  summary.physicalRows = rows.length;
  summary.eventCounts = counts;
  summary.requestHeaderConfig = undefined;
  summary.finalAssistantText = finalAssistantText;
  summary.finalAssistantSource = finalSource;
  summary.terminalTurn = events.filter((e) => e.type === 'turn/end').at(-1) ?? null;
  summary.assistantTextEvents = events.filter((e) => e.type === 'assistant/message' && e.hasNonBlankText);
  summary.assistantMessageCount = events.filter((e) => e.type === 'assistant/message').length;
  summary.userMessageEvents = events.filter((e) => e.type === 'user/message');
  summary.detailedEvents = events;
  summaries.push(summary);
}
const output = summaries.length === 1 ? summaries[0] : summaries;
const serialized = JSON.stringify(output, null, 2) + '\n';
if (evidenceFile) fs.writeFileSync(evidenceFile, serialized);
// Default terminal output is compact. DetailedEvents is still included in the evidence file.
if (!quiet) console.log(showTools ? serialized : JSON.stringify(output, null, 2));
