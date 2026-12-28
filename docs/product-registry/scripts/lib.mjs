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
  gaps: 'gaps.json',
  routes: 'routes.json',
  uiAssets: 'ui-assets.json'
};

export const surfaces = ['backend', 'productionFrontend', 'frontendDemo', 'gallery', 'prototype'];
export const routeFields = {
  productionFrontend: 'productionRoutes',
  prototype: 'prototypeRoutes',
  gallery: 'galleryRoutes',
  frontendDemo: 'frontendDemoRoutes'
};

export function readJson(file) {
  return JSON.parse(fs.readFileSync(file, 'utf8'));
}

export function loadCanonical() {
  const metadata = readJson(path.join(dataDir, dataFiles.metadata));
  const records = {};
  for (const key of Object.keys(dataFiles).filter((key) => key !== 'metadata')) {
    const doc = readJson(path.join(dataDir, dataFiles[key]));
    if (doc.schemaVersion !== metadata.schemaVersion || !Array.isArray(doc.records)) {
      throw new Error(`${key} must have matching schemaVersion and a records array`);
    }
    if (doc.records.some((record) => !record || typeof record !== 'object' || Array.isArray(record))) {
      throw new Error(`${key} contains a non-object record`);
    }
    records[key] = doc.records;
  }
  return { ...records, metadata };
}

export function loadRegistry() {
  const registry = loadCanonical();
  const { routes, interactions, capabilities, decisions, screens } = registry;
  for (const screen of screens) {
    for (const [surface, field] of Object.entries(routeFields)) {
      screen[field] = routes
        .filter((route) => route.surface === surface && route.addressable &&
          (route.screenId === screen.id || route.relatedScreenIds.includes(screen.id)))
        .flatMap((route) => [route.pattern, ...route.variants.filter((variant) => variant.startsWith('#'))]);
    }
    screen.relatedCapabilityIds = capabilities.filter((cap) => cap.screenIds.includes(screen.id)).map((cap) => cap.id);
    screen.relatedInteractionIds = interactions.filter((item) => item.screenId === screen.id).map((item) => item.id);
    screen.relatedDecisionIds = decisions.filter((decision) => decision.affectedScreenIds.includes(screen.id)).map((decision) => decision.id);
  }
  for (const capability of capabilities) {
    capability.interactionIds = interactions.filter((item) => item.capabilityId === capability.id).map((item) => item.id);
  }
  return registry;
}

export function git(args, options = {}) {
  try {
    const output = execFileSync('git', args, {
      cwd: repoRoot,
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'ignore'],
      maxBuffer: 64 * 1024 * 1024,
      ...options
    });
    return typeof output === 'string' ? output.trimEnd() : output;
  } catch {
    return null;
  }
}

export function existsAtRef(ref, p) {
  if (!p) return false;
  p = p.split('#')[0];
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
  if (ev.ref === 'runtime') return fs.existsSync(path.join(repoRoot, clean));
  return existsAtRef(ev.ref, clean);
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
