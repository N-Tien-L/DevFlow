#!/usr/bin/env node
/**
 * DevFlow Product Registry validator.
 * Uses Node built-ins only. No backend/DB required.
 * Validates: JSON syntax, schema-required/type/enum, duplicate IDs, broken references,
 * missing fields, missing evidence for IMPLEMENTED/APPROVED, NEW without dedupe evidence,
 * RESOLVED without verification, source existence, and generated Markdown drift.
 */
import fs from 'node:fs';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
import { loadRegistry, dataDir, registryDir, repoRoot, existsSource, statusCell } from './lib.mjs';

const errors = [];
const warnings = [];
const err = (msg) => errors.push(msg);
const warn = (msg) => warnings.push(msg);

function checkSchema(record, schemaName, label) {
  const schemaPath = path.join(registryDir, 'schemas', schemaName);
  if (!fs.existsSync(schemaPath)) { err(`missing schema ${schemaPath}`); return; }
  const schema = JSON.parse(fs.readFileSync(schemaPath, 'utf8'));
  for (const req of schema.required || []) {
    if (!(req in record)) err(`${label} missing required field '${req}' (${schemaName})`);
  }
  for (const [key, def] of Object.entries(schema.properties || {})) {
    if (!(key in record) || record[key] === undefined) continue;
    const val = record[key];
    const types = Array.isArray(def.type) ? def.type : def.type ? [def.type] : null;
    if (types) {
      const typeOk = types.some((t) => {
        if (t === 'null') return val === null;
        if (t === 'array') return Array.isArray(val);
        if (t === 'object') return val !== null && typeof val === 'object' && !Array.isArray(val);
        if (t === 'integer') return Number.isInteger(val);
        return typeof val === t;
      });
      if (!typeOk) err(`${label}.${key} has wrong type ${JSON.stringify(val).slice(0, 40)} (expected ${types.join('|')})`);
      if (!typeOk) continue;
    }
    if (def.enum && !def.enum.includes(val)) err(`${label}.${key} invalid enum '${val}' (allowed: ${def.enum.join(', ')})`);
    if (def.pattern && typeof val === 'string' && !new RegExp(def.pattern).test(val)) err(`${label}.${key} '${val}' does not match ${def.pattern}`);
  }
}

let registry;
try {
  registry = loadRegistry();
} catch (e) {
  console.error(JSON.stringify({ ok: false, errors: [`JSON load failed: ${e.message}`], warnings: [] }, null, 2));
  process.exit(1);
}
const { metadata, screens, capabilities, interactions, decisions, gaps } = registry;

// metadata
checkSchema(metadata, 'metadata.schema.json', 'metadata');
for (const key of ['implementationStatus', 'dataBinding', 'verificationStatus', 'designStatus', 'nextAction', 'gapLifecycle']) {
  const list = metadata.taxonomy?.[key];
  if (!Array.isArray(list) || !list.length) err(`metadata.taxonomy.${key} missing`);
}
const TAX = metadata.taxonomy || {};

// records schemas
for (const s of screens) checkSchema(s, 'screen.schema.json', `screen ${s.id || '?'}`);
for (const c of capabilities) checkSchema(c, 'capability.schema.json', `capability ${c.id || '?'}`);
for (const i of interactions) checkSchema(i, 'interaction.schema.json', `interaction ${i.id || '?'}`);
for (const d of decisions) checkSchema(d, 'decision.schema.json', `decision ${d.id || '?'}`);
for (const g of gaps) checkSchema(g, 'gap.schema.json', `gap ${g.id || '?'}`);

// duplicate IDs
const dupes = (arr, name) => {
  const set = new Set();
  for (const id of arr) {
    if (!id) { err(`${name} has record with missing id`); continue; }
    if (set.has(id)) err(`duplicate ${name} id ${id}`);
    set.add(id);
  }
  return set;
};
const S = dupes(screens.map((x) => x.id), 'screen');
const C = dupes(capabilities.map((x) => x.id), 'capability');
const I = dupes(interactions.map((x) => x.id), 'interaction');
const D = dupes(decisions.map((x) => x.id), 'decision');
const G = dupes(gaps.map((x) => x.id), 'gap');
// ensure unique across all categories
for (const [a, setA] of [['screen', S], ['capability', C], ['interaction', I], ['decision', D], ['gap', G]]) {
  for (const id of setA) if (!id.startsWith({ screen: 'SCR-', capability: 'CAP-', interaction: 'INT-', decision: 'DEC-', gap: 'GAP-' }[a])) err(`${a} id ${id} has wrong prefix`);
}

// references
for (const s of screens) {
  for (const x of s.relatedCapabilityIds) if (!C.has(x)) err(`screen ${s.id} references missing capability ${x}`);
  for (const x of s.relatedInteractionIds) if (!I.has(x)) err(`screen ${s.id} references missing interaction ${x}`);
  for (const x of s.relatedDecisionIds) if (!D.has(x)) err(`screen ${s.id} references missing decision ${x}`);
  if (s.parentScreenId && !S.has(s.parentScreenId)) err(`screen ${s.id} parent ${s.parentScreenId} not found`);
  for (const f of s.sourceFiles) {
    const ok = fs.existsSync(path.join(repoRoot, f)) || (() => { try { execFileSync('git', ['cat-file', '-e', `origin/develop:${f}`], { cwd: repoRoot, stdio: 'ignore' }); return true; } catch { return false; } })();
    if (!ok) err(`screen ${s.id} source file missing on worktree and origin/develop: ${f}`);
  }
  for (const ref of [...s.wireframeReferences, ...s.designReferences]) {
    const clean = ref.split('#')[0];
    if (clean.includes(' ') || clean.startsWith('http')) continue;
    if (!fs.existsSync(path.join(repoRoot, clean))) err(`screen ${s.id} reference file missing: ${ref}`);
  }
}
for (const c of capabilities) {
  for (const x of c.screenIds) if (!S.has(x)) err(`capability ${c.id} references missing screen ${x}`);
  for (const x of c.interactionIds) if (!I.has(x)) err(`capability ${c.id} references missing interaction ${x}`);
  for (const surface of ['backendImplementation', 'productionFrontendImplementation', 'frontendDemoImplementation', 'galleryImplementation', 'prototypeImplementation']) {
    const sp = c[surface];
    if (!sp || typeof sp !== 'object') { err(`capability ${c.id} missing ${surface}`); continue; }
    if (!TAX.implementationStatus?.includes(sp.status)) err(`capability ${c.id}.${surface}.status invalid ${sp.status}`);
    if (sp.dataBinding && !TAX.dataBinding?.includes(sp.dataBinding)) err(`capability ${c.id}.${surface}.dataBinding invalid ${sp.dataBinding}`);
    if (sp.status === 'IMPLEMENTED' && (!Array.isArray(sp.evidence) || sp.evidence.length === 0)) err(`capability ${c.id}.${surface} IMPLEMENTED without evidence`);
    for (const e of sp.evidence || []) if (!existsSource(e)) err(`capability ${c.id}.${surface} evidence missing: ${e.ref}:${e.path}`);
  }
  for (const e of c.evidence) if (!existsSource(e)) err(`capability ${c.id} evidence missing: ${e.ref}:${e.path}`);
}
for (const it of interactions) {
  if (!C.has(it.capabilityId)) err(`interaction ${it.id} references missing capability ${it.capabilityId}`);
  if (!S.has(it.screenId)) err(`interaction ${it.id} references missing screen ${it.screenId}`);
  if (!TAX.dataBinding?.includes(it.connectedDataSource) && it.connectedDataSource !== 'LOCAL') err(`interaction ${it.id} data source '${it.connectedDataSource}' not in taxonomy (dataBinding)`);
  if (it.connectedDataSource === 'LOCAL') warn(`interaction ${it.id} uses non-taxonomy data source LOCAL (should be LOCAL_STATE/NOT_APPLICABLE)`);
  if (!TAX.verificationStatus?.includes(it.verificationStatus)) err(`interaction ${it.id} invalid verificationStatus ${it.verificationStatus}`);
  if (!TAX.nextAction?.includes(it.nextAction)) err(`interaction ${it.id} invalid nextAction ${it.nextAction}`);
  for (const [surface, sp] of Object.entries(it.implementationBySurface || {})) {
    if (!TAX.implementationStatus?.includes(sp.status)) err(`interaction ${it.id}.${surface} invalid status ${sp.status}`);
    if (sp.status === 'IMPLEMENTED' && (!Array.isArray(sp.evidence) || sp.evidence.length === 0)) err(`interaction ${it.id}.${surface} IMPLEMENTED without evidence`);
    for (const e of sp.evidence || []) if (!existsSource(e)) err(`interaction ${it.id}.${surface} evidence missing: ${e.ref}:${e.path}`);
  }
  for (const e of it.evidence) if (!existsSource(e)) err(`interaction ${it.id} evidence missing: ${e.ref}:${e.path}`);
  if (it.nextAction === 'NEW') {
    // prove duplicate-check evidence exists on all relevant surfaces or via screen decisions
    const screen = screens.find((s) => s.id === it.screenId);
    const checkedSurfaces = ['productionFrontend', 'prototype', 'gallery'].filter((k) => {
      const sp = screen?.implementationBySurface?.[k];
      return sp && sp.status !== 'UNKNOWN';
    });
    if (checkedSurfaces.length < 2 || !it.evidence.length) err(`interaction ${it.id} nextAction NEW lacks duplicate-check evidence on production/prototype/gallery`);
  }
}
for (const s of screens) {
  for (const [surface, sp] of Object.entries(s.implementationBySurface || {})) {
    if (!TAX.implementationStatus?.includes(sp.status)) err(`screen ${s.id}.${surface} invalid status ${sp.status}`);
    if (sp.status === 'IMPLEMENTED' && (!Array.isArray(sp.evidence) || sp.evidence.length === 0)) err(`screen ${s.id}.${surface} IMPLEMENTED without evidence`);
    for (const e of sp.evidence || []) if (!existsSource(e)) err(`screen ${s.id}.${surface} evidence missing: ${e.ref}:${e.path}`);
  }
  if (!TAX.verificationStatus?.includes(s.verificationStatus)) err(`screen ${s.id} invalid verificationStatus ${s.verificationStatus}`);
  if (!TAX.designStatus?.includes(s.designStatus)) err(`screen ${s.id} invalid designStatus ${s.designStatus}`);
  if (!TAX.nextAction?.includes(s.nextAction)) err(`screen ${s.id} invalid nextAction ${s.nextAction}`);
  if (s.designStatus === 'APPROVED') {
    const approvedDecs = s.relatedDecisionIds.map((id) => decisions.find((d) => d.id === id)).filter((d) => d?.status === 'APPROVED');
    if (!approvedDecs.length) err(`screen ${s.id} APPROVED without linked APPROVED decision/approval evidence`);
  }
  if (s.nextAction === 'NEW') {
    const checked = ['productionFrontend', 'prototype', 'gallery'].filter((k) => {
      const sp = s.implementationBySurface?.[k];
      return sp && sp.status !== 'UNKNOWN';
    });
    const missingKnown = ['productionFrontend', 'prototype', 'gallery'].filter((k) => !s.implementationBySurface?.[k]);
    if (missingKnown.length || checked.length < 3) err(`screen ${s.id} nextAction NEW lacks complete production/prototype/gallery duplicate check`);
  }
  for (const e of s.evidence) if (!existsSource(e)) err(`screen ${s.id} evidence missing: ${e.ref}:${e.path}`);
}
for (const d of decisions) {
  if (!TAX.designStatus?.includes(d.status)) err(`decision ${d.id} invalid status ${d.status}`);
  if (d.status === 'APPROVED' && (!Array.isArray(d.approvalEvidence) || d.approvalEvidence.length === 0)) err(`decision ${d.id} APPROVED without approvalEvidence`);
  for (const e of [...d.approvalEvidence, ...d.evidence]) if (!existsSource(e)) err(`decision ${d.id} evidence missing: ${e.ref}:${e.path}`);
  for (const s of d.affectedScreenIds) if (!S.has(s)) err(`decision ${d.id} references missing screen ${s}`);
  if (d.supersededBy && !D.has(d.supersededBy)) err(`decision ${d.id} supersededBy ${d.supersededBy} not found`);
  if (d.nextAction === 'NEW') err(`decision ${d.id} should not use nextAction`);
}
for (const g of gaps) {
  if (!TAX.gapLifecycle?.includes(g.currentStatus)) err(`gap ${g.id} invalid lifecycle ${g.currentStatus}`);
  if (!['P0', 'P1', 'P2', 'P3'].includes(g.priority)) err(`gap ${g.id} invalid priority ${g.priority}`);
  if (!TAX.nextAction?.includes(g.recommendedNextAction)) err(`gap ${g.id} invalid recommendedNextAction ${g.recommendedNextAction}`);
  for (const s of g.relatedScreenIds) if (!S.has(s)) err(`gap ${g.id} references missing screen ${s}`);
  for (const c of g.relatedCapabilityIds) if (!C.has(c)) err(`gap ${g.id} references missing capability ${c}`);
  for (const it of g.relatedInteractionIds) if (!I.has(it)) err(`gap ${g.id} references missing interaction ${it}`);
  for (const e of [...g.currentEvidence, ...g.evidence]) if (!existsSource(e)) err(`gap ${g.id} evidence missing: ${e.ref}:${e.path}`);
  if (g.currentStatus === 'RESOLVED') {
    const hasVerification = /RUNTIME_VERIFIED|TEST_VERIFIED|verification|verified|test/i.test(g.verificationRequirement || '') && Array.isArray(g.evidence) && g.evidence.length > 0;
    if (!hasVerification || !g.currentEvidence.length) err(`gap ${g.id} RESOLVED without verification evidence`);
  }
  if (g.recommendedNextAction === 'NEW') {
    if (!g.existingReusableImplementation || Object.keys(g.existingReusableImplementation || {}).length) err(`gap ${g.id} NEW must have checked existing reusable implementations and recorded none`);
  }
}

// baseline freshness hint: metadata baseline must match current registry baseline only when stale check run separately
if (!metadata.baseline?.head || !metadata.baseline?.originDevelop) err('metadata baseline missing head/originDevelop');

// Reference GAP-ID reconciliation: every GAP-001..GAP-058 from register present
const gapSource = path.join(repoRoot, 'docs/component-gallery/audit/04-GAP_REGISTER.md');
if (fs.existsSync(gapSource)) {
  const txt = fs.readFileSync(gapSource, 'utf8');
  for (let n = 1; n <= 58; n++) {
    const id = `GAP-${String(n).padStart(3, '0')}`;
    if (new RegExp(`### ${id}\\b`).test(txt) && !G.has(id)) err(`existing ${id} from GAP_REGISTER missing in registry`);
  }
}

// Markdown drift check via generate --check
if (!errors.length) {
  try {
    execFileSync(process.execPath, [path.join(registryDir, 'scripts/generate.mjs'), '--check'], { cwd: repoRoot, stdio: 'pipe' });
  } catch (e) {
    const out = (e.stdout?.toString?.() || '') + (e.stderr?.toString?.() || '');
    let stale = [];
    try { stale = JSON.parse(out).stale || []; } catch { stale = []; }
    if (stale.length) err(`generated Markdown differs from JSON (run generate.mjs): ${stale.join(', ')}`);
    else err(`generate --check failed: ${out.trim().slice(0, 300)}`);
  }
}

const report = {
  ok: errors.length === 0,
  checkedAt: new Date().toISOString(),
  counts: { screens: screens.length, capabilities: capabilities.length, interactions: interactions.length, decisions: decisions.length, gaps: gaps.length },
  errors,
  warnings
};
console.log(JSON.stringify(report, null, 2));
process.exit(report.ok ? 0 : 1);
