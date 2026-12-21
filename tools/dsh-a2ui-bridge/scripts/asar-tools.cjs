// Development-only helper: bounded inspection of the installed DSH app.asar.
// Run with ELECTRON_RUN_AS_NODE=1 using the DSH Electron executable.
//   asar-tools.cjs list <dir>
//   asar-tools.cjs resolve <package-name>
//   asar-tools.cjs search <dir> <literal> [maxMatches]
//   asar-tools.cjs read <file> [fromLine] [toLine]
'use strict';
const fs = require('node:fs');
const path = require('node:path');

const installDir = process.env.DSH_INSTALL_DIR;
if (!installDir) throw new Error('DSH_INSTALL_DIR is not set');
// DSH_INSTALL_DIR = <dsh>/node_modules/@deepseek-ai/dsh; package root is three levels up.
const root = path.resolve(installDir, '../../..');
const [cmd, a, b, c] = process.argv.slice(2);

if (cmd === 'list') {
  const dir = path.resolve(root, a);
  for (const name of fs.readdirSync(dir).slice(0, 300)) {
    const st = fs.statSync(path.join(dir, name));
    console.log((st.isDirectory() ? 'd ' : 'f ') + String(st.size).padStart(10) + ' ' + name);
  }
} else if (cmd === 'resolve') {
  console.log(path.dirname(require.resolve(a + '/package.json', { paths: [root] })));
} else if (cmd === 'search') {
  const dir = path.resolve(root, a);
  const needle = b.toLowerCase();
  const maxMatches = Number(c || 25);
  let matches = 0;
  const maxBytes = 2 * 1024 * 1024;
  const walk = (d, depth) => {
    if (matches >= maxMatches || depth > 6) return;
    let entries;
    try { entries = fs.readdirSync(d, { withFileTypes: true }); } catch { return; }
    for (const ent of entries) {
      if (matches >= maxMatches) return;
      const p = path.join(d, ent.name);
      if (ent.isDirectory()) { if (ent.name !== 'node_modules' && ent.name !== '.git') walk(p, depth + 1); continue; }
      if (!/\.(?:[cm]?[jt]sx?|json|md|ya?ml)$/i.test(ent.name)) continue;
      let st;
      try { st = fs.statSync(p); } catch { continue; }
      if (st.size > maxBytes) continue;
      let text;
      try { text = fs.readFileSync(p, 'utf8'); } catch { continue; }
      const lines = text.split(/\r?\n/);
      let shown = 0;
      for (let i = 0; i < lines.length && matches < maxMatches; i++) {
        if (lines[i].toLowerCase().includes(needle)) {
          if (shown === 0) console.log('## ' + path.relative(root, p));
          console.log(String(i + 1).padStart(5) + ': ' + lines[i].slice(0, 240));
          shown++; matches++;
        }
      }
    }
  };
  walk(dir, 0);
  if (matches === 0) console.log('(no matches)');
} else if (cmd === 'read') {
  const file = path.resolve(root, a);
  const from = Number(b || 1);
  const to = Number(c || from + 199);
  const lines = fs.readFileSync(file, 'utf8').split(/\r?\n/);
  for (let i = from; i <= Math.min(to, lines.length); i++) console.log(String(i).padStart(5) + ': ' + lines[i]);
  console.log('(total ' + lines.length + ' lines)');
} else {
  console.error('unknown command');
  process.exitCode = 2;
}
