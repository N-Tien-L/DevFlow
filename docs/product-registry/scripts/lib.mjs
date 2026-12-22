import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { execFileSync } from 'node:child_process';

export const scriptDir = path.dirname(fileURLToPath(import.meta.url));
export const registryDir = path.resolve(scriptDir, '..');
export const repoRoot = path.resolve(registryDir, '../..');
export const dataDir = path.join(registryDir, 'data');

export const dataFiles = {
  metadata: 'metadata.json',
  screens: 'screens.json',
  capabilities: 'capabilities.json',
  interactions: 'interactions.json',
  decisions: 'decisions.json',
  gaps: 'gaps.json'
};

export function readJson(file) {
  return JSON.parse(fs.readFileSync(file, 'utf8'));
}

export function loadRegistry() {
  const metadata = readJson(path.join(dataDir, dataFiles.metadata));
  const records = {};
  for (const key of ['screens', 'capabilities', 'interactions', 'decisions', 'gaps']) {
    const doc = readJson(path.join(dataDir, dataFiles[key]));
    records[key] = Array.isArray(doc.records) ? doc.records : [];
  }
  return { ...records, metadata };
}

export function git(args, options = {}) {
  try {
    return execFileSync('git', args, {
      cwd: repoRoot,
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'ignore'],
      maxBuffer: 64 * 1024 * 1024,
      ...options
    }).trimEnd();
  } catch {
    return null;
  }
}

export function existsAtRef(ref, p) {
  if (!p || p.includes('#') || p.includes(' ')) {
    const clean = p.split('#')[0];
    if (!clean) return false;
    return existsAtRef(ref, clean);
  }
  if (ref === 'worktree') return fs.existsSync(path.join(repoRoot, p));
  const out = git(['cat-file', '-e', `${ref}:${p}`]);
  return out !== null;
}

export function existsSource(ev) {
  if (!ev || !ev.path) return false;
  const clean = ev.path.split('#')[0];
  if (!clean) return false;
  if (ev.ref === 'worktree') return fs.existsSync(path.join(repoRoot, clean));
  if (ev.ref === 'develop') return existsAtRef('origin/develop', clean);
  // runtime evidence: file or directory in worktree
  return fs.existsSync(path.join(repoRoot, clean));
}

export function listSourceRefs(sourceFiles = []) {
  return sourceFiles.map((p) => ({ ref: fs.existsSync(path.join(repoRoot, p)) ? 'worktree' : 'develop', path: p }));
}

export function sourceExists(p) {
  if (p.includes('#') || p.startsWith('http')) return true;
  return fs.existsSync(path.join(repoRoot, p)) || existsAtRef('origin/develop', p);
}

export function mdEscape(value) {
  return String(value ?? '')
    .replace(/\r?\n/g, ' ')
    .replace(/\|/g, '\\|')
    .trim();
}

export function linkList(ids, prefix) {
  if (!Array.isArray(ids) || ids.length === 0) return '—';
  return ids.map((id) => `${prefix}${mdEscape(id)}`).join(', ');
}

export function statusCell(surface) {
  if (!surface) return 'UNKNOWN';
  const s = surface.status || 'UNKNOWN';
  const d = surface.dataBinding ? ` · ${surface.dataBinding}` : '';
  return `${s}${d}`;
}

export const generatedBanner = (source) =>
  `<!-- GENERATED FILE — do not edit tables by hand. Source: docs/product-registry/data/${source}. Run: node docs/product-registry/scripts/generate.mjs -->`;
