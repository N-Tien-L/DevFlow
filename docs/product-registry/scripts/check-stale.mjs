#!/usr/bin/env node
/**
 * Staleness detector for the DevFlow Product Registry.
 * Compares the registry baseline (data/metadata.json) with:
 *  - current origin/develop
 *  - current HEAD
 *  - current working tree changes (tracked)
 *  - current untracked related source files
 * and reports which screens, capabilities, interactions, decisions and gaps are affected
 * by changed source/evidence and need reverification.
 *
 * Read-only: never updates statuses and never turns implementation into missing.
 */
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { loadRegistry, repoRoot, registryDir, git } from './lib.mjs';

const json = process.argv.includes('--json');
const registry = loadRegistry();
const { metadata, screens, capabilities, interactions, decisions, gaps } = registry;

const currentHead = git(['rev-parse', 'HEAD']) || '';
const currentDevelop = git(['rev-parse', 'origin/develop']) || '';
const currentBranch = git(['branch', '--show-current']) || '';
const baseline = metadata.baseline || {};
const baseHead = baseline.head || '';
const baseDevelop = baseline.originDevelop || '';

const changedDevelop = (baseDevelop && currentDevelop && baseDevelop !== currentDevelop)
  ? (git(['diff', '--name-only', `${baseDevelop}..${currentDevelop}`]) || '').split('\n').filter(Boolean)
  : [];
const changedHead = (baseHead && currentHead && baseHead !== currentHead)
  ? (git(['diff', '--name-only', `${baseHead}..${currentHead}`]) || '').split('\n').filter(Boolean)
  : [];

const statusLines = (git(['status', '--porcelain=v1', '--untracked-files=all']) || '').split('\n').filter(Boolean);
const worktreeChanged = statusLines.map((line) => line.slice(3)).filter((p) => p && !p.startsWith('docs/product-registry/') && !p.startsWith('.commandcode/'));
const untracked = statusLines.filter((l) => l.startsWith('??')).map((l) => l.slice(3));
const relatedUntracked = untracked.filter((p) => /^(docs\/component-gallery\/|frontend\/|backend\/)/.test(p) && !p.startsWith('docs/product-registry/') && !/node_modules|\/dist\//.test(p));

// Fingerprint drift: recorded files in the baseline snapshot must match current bytes.
const fingerprintDrift = [];
for (const [p, expected] of Object.entries(baseline.workingTreeFingerprints || {})) {
  if (p.startsWith('docs/product-registry/')) continue;
  const full = path.join(repoRoot, p);
  if (!fs.existsSync(full)) {
    fingerprintDrift.push({ path: p, state: 'missing', expected, current: null });
    continue;
  }
  if (/\.(png|jpg|jpeg)$/i.test(p)) continue;
  const current = crypto.createHash('sha256').update(fs.readFileSync(full)).digest('hex');
  if (current !== expected) fingerprintDrift.push({ path: p, state: 'changed', expected, current });
}
const recordedFingerprints = new Set(Object.keys(baseline.workingTreeFingerprints || {}));
if (Array.isArray(baseline.snapshotPaths)) {
  for (const p of baseline.snapshotPaths) {
    if (p.startsWith('docs/product-registry/') || recordedFingerprints.has(p)) continue;
    const full = path.join(repoRoot, p);
    if (!fs.existsSync(full)) {
      fingerprintDrift.push({ path: p, state: 'missing-since-baseline', expected: null, current: null });
      continue;
    }
    if (/\.(png|jpg|jpeg)$/i.test(p)) continue;
    fingerprintDrift.push({ path: p, state: 'new-since-baseline', expected: null, current: crypto.createHash('sha256').update(fs.readFileSync(full)).digest('hex') });
  }
}

// Only changes relative to the captured baseline matter. Files already captured in the baseline
// snapshot (including dirty/untracked files) are not stale by themselves.
const relatedWorktree = worktreeChanged.filter((p) => /^(docs\/component-gallery\/|frontend\/|backend\/)/.test(p) && !p.startsWith('docs/product-registry/'));
const snapshotSet = new Set(baseline.snapshotPaths || []);
const newRelatedFiles = [...new Set([...relatedWorktree, ...relatedUntracked])].filter((p) => !snapshotSet.has(p));
const fingerprintChangedPaths = fingerprintDrift.map((f) => f.path);
const changedSet = new Set([...changedDevelop, ...changedHead, ...newRelatedFiles, ...fingerprintChangedPaths]);

const matchesPath = (candidate, changed) => {
  if (!candidate || candidate.includes('#') || candidate.startsWith('http')) return false;
  const c = candidate.replace(/\/$/, '');
  return changed === c || changed.startsWith(c + '/');
};

const evidenceHits = (record) => {
  const hits = new Set();
  const addPaths = (list) => {
    for (const p of list || []) {
      if (typeof p === 'string') { if (changedSet.has(p)) hits.add(p); }
      else if (p && p.path) {
        for (const ch of changedSet) if (matchesPath(p.path, ch)) hits.add(ch);
      }
    }
  };
  addPaths(record.sourceFiles);
  addPaths(record.evidence);
  for (const sp of Object.values(record.implementationBySurface || {})) addPaths(sp?.evidence);
  for (const sp of [record.backendImplementation, record.productionFrontendImplementation, record.frontendDemoImplementation, record.galleryImplementation, record.prototypeImplementation]) addPaths(sp?.evidence);
  addPaths(record.currentEvidence);
  for (const k of ['backend', 'productionFrontend', 'prototype']) {
    const obj = record.currentImplementation?.[k];
    if (Array.isArray(obj)) addPaths(obj);
  }
  addPaths(record.approvalEvidence);
  return [...hits].sort();
};

const affected = {
  screens: [], capabilities: [], interactions: [], decisions: [], gaps: []
};
const pushIf = (bucket, record, hits, extra = []) => {
  if (hits.length || extra.length) bucket.push({ id: record.id, name: record.name || record.title || record.label, hits, reasons: extra });
};

for (const s of screens) {
  const hits = evidenceHits(s);
  const reasons = [];
  for (const ch of changedSet) if (s.sourceFiles?.some((p) => matchesPath(p, ch))) { if (!hits.includes(ch)) hits.push(ch); }
  if (baseline.workingTreeFingerprints && fingerprintDrift.some((f) => s.sourceFiles?.includes(f.path) || s.evidence?.some((e) => e.path === f.path))) reasons.push('worktree-fingerprint-changed');
  pushIf(affected.screens, s, [...new Set(hits)].sort(), reasons);
}
for (const c of capabilities) pushIf(affected.capabilities, c, evidenceHits(c));
for (const i of interactions) pushIf(affected.interactions, i, evidenceHits(i));
for (const d of decisions) pushIf(affected.decisions, d, evidenceHits(d));
for (const g of gaps) {
  const hits = evidenceHits(g);
  if (baseline.workingTreeFingerprints && fingerprintDrift.some((f) => (g.currentEvidence || []).some((e) => e.path === f.path))) hits.push('worktree-fingerprint-changed');
  pushIf(affected.gaps, g, [...new Set(hits)].sort());
}

const baselineDrift = [];
if (baseHead !== currentHead) baselineDrift.push({ kind: 'HEAD', baseline: baseHead, current: currentHead, changedFiles: changedHead });
if (baseDevelop !== currentDevelop) baselineDrift.push({ kind: 'origin/develop', baseline: baseDevelop, current: currentDevelop, changedFiles: changedDevelop });
if (baseline.branch !== currentBranch) baselineDrift.push({ kind: 'branch', baseline: baseline.branch, current: currentBranch });
if (fingerprintDrift.length) baselineDrift.push({ kind: 'working-tree-fingerprints', files: fingerprintDrift });
// Baseline snapshot deliberately includes the captured uncommitted worktree. Staleness is when
// tracked refs or recorded file fingerprints drifted, or new related source appeared since capture.
const stale = baselineDrift.length > 0 || newRelatedFiles.length > 0;
const report = {
  ok: !stale,
  status: stale ? 'NEEDS_REVERIFICATION' : 'IN_SYNC',
  checkedAt: new Date().toISOString(),
  baseline: {
    capturedAt: baseline.capturedAt, branch: baseline.branch, head: baseHead, originDevelop: baseDevelop, mergeBase: baseline.mergeBase
  },
  current: {
    branch: currentBranch, head: currentHead, originDevelop: currentDevelop,
    trackedWorkingTreeChanges: worktreeChanged.filter((p) => !untracked.includes(p)),
    untrackedRelatedSource: relatedUntracked,
    untrackedCount: untracked.length
  },
  baselineDrift,
  newRelatedFiles,
  affectedCounts: Object.fromEntries(Object.entries(affected).map(([k, v]) => [k, v.length])),
  affected,
  guidance: 'This script never edits data/statuses. Reverify affected records against source/runtime, update evidence + lastVerifiedAt/sourceRevision in data/*.json, run generate.mjs and validate.mjs. Do not mark missing without checking every surface (production, prototype, gallery, demo).'
};

if (json) {
  console.log(JSON.stringify(report, null, 2));
} else {
  console.log(`Registry staleness check: ${report.status}`);
  console.log(`Baseline: ${baseHead.slice(0, 7)} / develop ${baseDevelop.slice(0, 7)} @ ${baseline.capturedAt}`);
  console.log(`Current:  ${currentHead.slice(0, 7)} / develop ${currentDevelop.slice(0, 7)} on ${currentBranch}`);
  if (baselineDrift.length) {
    console.log('\nBaseline drift:');
    for (const d of baselineDrift) {
      if (d.kind === 'working-tree-fingerprints') {
        console.log(`- working-tree-fingerprints: ${d.files.length} file(s) differ from baseline fingerprint`);
        for (const f of d.files) console.log(`   ${f.state}: ${f.path}`);
      } else if (d.changedFiles) {
        console.log(`- ${d.kind}: ${d.baseline?.slice(0, 7)} -> ${d.current?.slice(0, 7)} (${d.changedFiles.length} files changed)`);
        for (const f of d.changedFiles.slice(0, 40)) console.log(`   ${f}`);
        if (d.changedFiles.length > 40) console.log(`   ... +${d.changedFiles.length - 40} more`);
      } else {
        console.log(`- ${d.kind}: ${d.baseline} -> ${d.current}`);
      }
    }
  }
  if (worktreeChanged.length) console.log(`\nWorking tree changes: ${worktreeChanged.length} file(s) (baseline snapshot includes captured dirty worktree)`);
  if (relatedUntracked.length) console.log(`Untracked related source: ${relatedUntracked.length} file(s) (baseline snapshot includes captured untracked files)`);
  if (newRelatedFiles.length) console.log(`New related files since baseline: ${newRelatedFiles.length}`);
  console.log('\nRecords requiring reverification:');
  for (const [kind, list] of Object.entries(affected)) {
    console.log(`  ${kind}: ${list.length}`);
    for (const item of list.slice(0, 25)) console.log(`   - ${item.id} ${item.name || ''} <- ${[...item.hits, ...(item.reasons || [])].slice(0, 3).join(', ')}${(item.hits.length + (item.reasons || []).length) > 3 ? ' …' : ''}`);
    if (list.length > 25) console.log(`   ... +${list.length - 25} more (use --json)`);
  }
  console.log('\nNo statuses were changed. Reverify affected records with their JSON evidence.');
}
process.exit(0);
