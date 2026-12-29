#!/usr/bin/env node
import fs from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { existsSource, git, loadCanonical, readJson, registryDir, repoRoot, routeFields, surfaces } from './lib.mjs';

const errors = [];
const warnings = [];
const fail = (message) => errors.push(message);
const schemaDir = path.join(registryDir, 'schemas');
const schemas = new Map();
const object = (value) => value !== null && typeof value === 'object' && !Array.isArray(value);
const schema = (file) => {
  if (!schemas.has(file)) schemas.set(file, readJson(path.join(schemaDir, file)));
  return schemas.get(file);
};

function check(value, definition, label) {
  if (definition.$ref) {
    const [file, pointer] = definition.$ref.split('#/');
    const target = pointer.split('/').reduce((node, key) => node[key], schema(file));
    check(value, target, label);
    return;
  }
  const types = [definition.type].flat().filter(Boolean);
  const actual = value === null ? 'null' : Array.isArray(value) ? 'array' : typeof value;
  if (types.length && !types.some((type) => type === actual || (type === 'integer' && Number.isInteger(value)))) {
    fail(`${label} expected ${types.join(' or ')}, got ${actual}`);
    return;
  }
  if (definition.enum && !definition.enum.includes(value)) fail(`${label} invalid enum value ${value}`);
  if (definition.pattern && !new RegExp(definition.pattern).test(value)) fail(`${label} invalid format`);
  if (Array.isArray(value) && definition.items) {
    value.forEach((item, index) => check(item, definition.items, `${label}[${index}]`));
  }
  if (!object(value)) return;
  for (const key of definition.required || []) {
    if (!Object.hasOwn(value, key)) fail(`${label} missing required field ${key}`);
  }
  for (const [key, child] of Object.entries(value)) {
    const rule = definition.properties?.[key] ?? definition.additionalProperties;
    if (rule === false) fail(`${label} unexpected field ${key}`);
    else if (object(rule)) check(child, rule, `${label}.${key}`);
  }
}

const evidenceCache = new Map();
function verifyReference(ref, label) {
  const key = `${ref.ref}:${ref.path}`;
  if (!evidenceCache.has(key)) {
    const safePath = ref.path && !path.isAbsolute(ref.path) && !ref.path.split(/[\\/]/).includes('..');
    evidenceCache.set(key, Boolean(safePath && existsSource(ref)));
  }
  if (!evidenceCache.get(key)) fail(`${label} evidence missing: ${key}`);
}

function evidenceIn(value, label) {
  if (Array.isArray(value)) {
    value.forEach((item) => evidenceIn(item, label));
  } else if (object(value)) {
    if (typeof value.ref === 'string' && typeof value.path === 'string') verifyReference(value, label);
    else Object.values(value).forEach((item) => evidenceIn(item, label));
  }
}

function recordedPass(evidence, kind) {
  if (evidence.kind !== kind || evidence.result !== 'PASS' || !evidence.resultPointer?.length ||
    !evidence.observedAt || !Number.isFinite(Date.parse(evidence.observedAt)) ||
    !evidence.recordedRevision || !evidence.scenario || !evidence.scope ||
    !Object.keys(evidence.fingerprints ?? {}).length ||
    !['runtime','worktree'].includes(evidence.ref) || !evidence.path.endsWith('.json')) return false;
  try {
    const log = readJson(path.join(repoRoot, evidence.path));
    const value = evidence.resultPointer.reduce((node, key) => node && Object.hasOwn(node, key) ? node[key] : undefined, log);
    return [0, 'PASS', 'passed'].includes(value);
  } catch {
    return false;
  }
}

function semantic(registry) {
  const { metadata, screens, capabilities, interactions, decisions, gaps, routes, uiAssets } = registry;
  const ids = new Set();
  const indexes = {};
  for (const [name, records] of Object.entries(registry)) {
    if (name === 'metadata') continue;
    indexes[name] = new Map();
    for (const record of records) {
      if (ids.has(record.id)) fail(`duplicate ID ${record.id}`);
      ids.add(record.id);
      indexes[name].set(record.id, record);
      evidenceIn(record, record.id);
    }
  }
  const link = (id, group, label) => {
    if (!indexes[group].has(id)) fail(`${label} references missing ${group} ID ${id}`);
    return indexes[group].get(id);
  };
  const links = (record, fields) => {
    for (const [field, group] of Object.entries(fields)) {
      const members = record[field] || [];
      if (new Set(members).size !== members.length) fail(`${record.id} duplicate reference in ${field}`);
      members.forEach((id) => link(id, group, record.id));
    }
  };

  for (const record of [...screens, ...capabilities, ...interactions]) {
    const bySurface = record.implementationBySurface ??
      Object.fromEntries(surfaces.map((surface) => [surface, record[`${surface}Implementation`]]));
    for (const [surface, entry] of Object.entries(bySurface)) {
      if (['IMPLEMENTED','PARTIAL','VISUAL_ONLY'].includes(entry.status) && !entry.evidence.length) fail(`${record.id} ${surface} ${entry.status} without evidence`);
      if (entry.status === 'NOT_IMPLEMENTED' && !entry.checkedScope?.some((e) => e.note && ['develop','worktree'].includes(e.ref))) fail(`${record.id} ${surface} NOT_IMPLEMENTED without checked scope evidence`);
      if (['prototype','gallery','frontendDemo'].includes(surface) &&
        ['API_CONNECTED','REALTIME_CONNECTED','SERVER_MANAGED'].includes(entry.dataBinding)) fail(`${record.id} ${surface} claims live data binding for a local surface`);
    }
    const proof = record.verificationEvidence || [];
    if (record.verificationStatus === 'RUNTIME_VERIFIED' && !proof.some((e) => recordedPass(e, 'RUNTIME_RESULT'))) fail(`${record.id} RUNTIME_VERIFIED without recorded runtime evidence`);
    if (record.verificationStatus === 'TEST_PASSED' && !proof.some((e) => recordedPass(e, 'TEST_RESULT'))) fail(`${record.id} TEST_PASSED without recorded test result`);
    if (record.verificationStatus === 'TEST_EXISTS' && !proof.some((e) => e.kind === 'TEST_DEFINITION')) fail(`${record.id} TEST_EXISTS without test definition`);
    if (record.verificationStatus === 'STALE_EVIDENCE' && !proof.some((e) => Object.keys(e.fingerprints ?? {}).length)) fail(`${record.id} STALE_EVIDENCE lacks historical fingerprints`);
    if (record.nextAction === 'NEW') checkNew(record);
  }

  function checkNew(record) {
    const proof = record.duplicateCheck || [];
    const relevant = ['productionFrontend','prototype','gallery','wireframes','designDecisions'];
    if (!record.requirement || !relevant.every((surface) => proof.some((e) => e.surface === surface && e.note && e.ref && e.path))) {
      fail(`${record.id} NEW without requirement and duplicate-check evidence`);
    }
  }

  for (const record of screens) {
    if (record.parentScreenId) link(record.parentScreenId, 'screens', record.id);
    if (record.designStatus === 'APPROVED') fail(`${record.id} approval belongs on a scoped design decision`);
    for (const field of [...Object.values(routeFields), 'relatedCapabilityIds','relatedInteractionIds','relatedDecisionIds']) {
      if (Object.hasOwn(record, field)) fail(`${record.id} stores derived field ${field}`);
    }
  }
  const activeGap = (gap) => gap && !['RESOLVED','DUPLICATE','INVALIDATED'].includes(gap.currentStatus);
  const mandatory = (capId) => interactions.filter((item) => item.capabilityId === capId);
  for (const record of capabilities) {
    links(record, { screenIds: 'screens' });
    if (Object.hasOwn(record, 'interactionIds')) fail(`${record.id} stores derived interactionIds`);
    const delivery = record.delivery;
    links({ ...delivery, id: record.id }, {
      blockerGapIds: 'gaps', approvalDecisionIds: 'decisions', reviewedInteractionIds: 'interactions'
    });
    const reverse = gaps.filter(g => g.blockingCapabilityIds?.includes(record.id)).map(g => g.id);
    const allBlockers = new Set([...reverse, ...delivery.blockerGapIds]);
    for (const id of allBlockers) {
      if (!reverse.includes(id) || !delivery.blockerGapIds.includes(id)) fail(record.id + ' inconsistent blocker ' + id);
    }
    const blockers = [...allBlockers].some(id => activeGap(indexes.gaps.get(id)));
    if (delivery.migrationReadiness === 'BLOCKED' && !blockers) fail(`${record.id} BLOCKED without an active blocker`);
    if (delivery.migrationReadiness !== 'READY') continue;
    if (blockers) fail(`${record.id} MIGRATION_READY with unresolved blocker`);
    const approvals = (delivery.approvalDecisionIds ?? []).map(id => indexes.decisions.get(id));
    if (!record.screenIds.length || !record.screenIds.every(screen =>
      approvals.some(d => d?.status === 'APPROVED' && d.approvalScope === 'COMPONENT_DESIGN' &&
        d.affectedScreenIds.includes(screen)))) fail(record.id + ' approval outside migration scope');
    const reviewed = delivery.evidence ?? [];
    const documented = entries => entries?.every(value => value.trim().length > 0);
    if (!reviewed.some(e => e.ref === 'develop' && e.note?.trim()) ||
        !reviewed.some(e => e.ref === 'worktree' && e.note?.trim()) ||
        !documented(delivery.mockDependencies) || !documented(delivery.productionAdapters))
      fail(record.id + ' missing production contract or prototype parity review');
    if (delivery.designApproval !== 'APPROVED' || record.prototypeImplementation.status !== 'IMPLEMENTED' ||
      !mandatory(record.id).length || delivery.businessParity !== 'VERIFIED' || delivery.contractCompatibility !== 'VERIFIED' ||
      mandatory(record.id).some((item) => !delivery.reviewedInteractionIds?.includes(item.id) ||
        !['RUNTIME_VERIFIED','TEST_PASSED'].includes(item.verificationStatus))) {
      fail(`${record.id} MIGRATION_READY lacks scoped approval, parity, contract, verified interactions or adapter assessment`);
    }
  }
  for (const item of interactions) {
    const capability = link(item.capabilityId, 'capabilities', item.id);
    link(item.screenId, 'screens', item.id);
    if (capability && !capability.screenIds.includes(item.screenId)) fail(`${item.id} screen relationship missing from ${capability.id}`);
  }
  for (const decision of decisions) {
    links(decision, { affectedScreenIds: 'screens' });
    if (decision.supersededBy) link(decision.supersededBy, 'decisions', decision.id);
    if (decision.status === 'APPROVED' &&
      (decision.approvalScope === 'UNCONFIRMED' || !decision.approvalEvidence.some((e) => e.note && e.ref !== 'runtime'))) {
      fail(`${decision.id} APPROVED without scoped approval evidence`);
    }
  }
  for (const gap of gaps) {
    links(gap, { relatedScreenIds: 'screens', relatedCapabilityIds: 'capabilities', relatedInteractionIds: 'interactions' });
    links(gap, { blockingCapabilityIds: 'capabilities' });
    for (const id of gap.blockingCapabilityIds ?? []) {
      if (!gap.relatedCapabilityIds.includes(id)) fail(gap.id + ' blocker outside related capabilities ' + id);
    }
    if (gap.relatedCapabilityIds.length && !gap.relatedCapabilityIds.some(id => indexes.capabilities.get(id)?.module === gap.module))
      warnings.push(gap.id + ' cross-module gap, review ownership');
    for (const ref of gap.dependencies) {
      if (ref.startsWith('GAP-')) link(ref, 'gaps', gap.id);
      else if (ref.startsWith('DEC-')) link(ref, 'decisions', gap.id);
      else if (ref.startsWith('openspec/')) verifyReference({ ref: 'develop', path: ref }, gap.id);
    }
    if (gap.restrictedDemo !== (gap.scope === 'RESTRICTED_DEMO') || gap.restrictedDemo !== (gap.id === 'GAP-058')) fail(`${gap.id} invalid restricted demo scope`);
    if (gap.currentStatus === 'PARTIALLY_RESOLVED' && (!gap.partialCriterion || !gap.currentEvidence.some((e) => e.symbol))) fail(`${gap.id} PARTIALLY_RESOLVED without evidence for a specific criterion`);
    if (gap.currentStatus === 'DEFERRED' && (!gap.deferral || !gap.assessment)) fail(`${gap.id} DEFERRED without a deferral scope and rationale`);
    if (gap.currentStatus === 'RESOLVED' && !gap.resolutionEvidence?.some((e) => recordedPass(e, 'RUNTIME_RESULT') || recordedPass(e, 'TEST_RESULT'))) fail(`${gap.id} RESOLVED without recorded verification`);
    if (gap.recommendedNextAction === 'NEW') checkNew(gap);
  }
  for (let number = 1; number <= 60; number++) {
    const id = `GAP-${String(number).padStart(3, '0')}`;
    if (!indexes.gaps.has(id)) fail(`missing historical ${id}`);
  }

  const screenContracts = new Map([
    ['#product/calendar', 'SCR-BOARD-002'], ['#product/first-board', 'SCR-BOARD-002'],
    ['#product/mfa', 'SCR-AUTH-007'], ['/login pending MFA challenge', 'SCR-AUTH-007'],
    ['#product/triage/:prId', 'SCR-GITCI-002'], ['#product/:page/task/:taskId', 'SCR-BOARD-007'],
    ['#product/triage/:prId/task/:taskId', 'SCR-BOARD-007'], ['(ChatPanel floating overlay)', 'SCR-AI-001']
  ]);
  for (const [pattern, screen] of screenContracts) {
    const surface = pattern.startsWith('#') ? 'prototype' : 'productionFrontend';
    if (!routes.some(r => r.surface === surface && r.pattern === pattern && r.screenId === screen))
      fail(pattern + ' missing or wrong logical screen, expected ' + screen);
  }
  const routeKeys = new Set();
  for (const route of routes) {
    const key = `${route.surface}:${route.pattern}`;
    if (routeKeys.has(key)) fail(`duplicate route ${key}`);
    routeKeys.add(key);
    if (route.screenId) link(route.screenId, 'screens', route.id);
    else if (!route.unmappedReason) fail(`${route.id} orphan route without a documented reason`);
    links(route, { relatedScreenIds: 'screens' });
  }
  for (const asset of uiAssets) {
    links(asset, { screenIds: 'screens', capabilityIds: 'capabilities', interactionIds: 'interactions', decisionIds: 'decisions' });
    if (asset.galleryReadiness === 'GALLERY_READY' && !asset.previewPatterns.length) fail(`${asset.id} GALLERY_READY without a preview`);
    asset.previewPatterns.forEach((pattern) => {
      if (!routeKeys.has(`gallery:${pattern}`)) fail(`${asset.id} unknown Gallery preview ${pattern}`);
    });
    if (asset.productionEquivalent) verifyReference({ ref: 'develop', path: asset.productionEquivalent }, asset.id);
  }

  const app = git(['show', 'origin/develop:frontend/src/App.tsx']);
  const gallery = 'docs/component-gallery/src/';
  const readSource = (file) => fs.readFileSync(path.join(repoRoot, gallery, file), 'utf8');
  const productPages = [...readSource('product/routes.ts').matchAll(/(?:const (?:allP|p)ages[^=]*=\s*\[)([^\]]+)\]/g)].flatMap((match) => [...match[1].matchAll(/"([^"]+)"/g)].map((item) => item[1]));
  const identity = readSource('product/identity/contract.ts');
  const identityPages = [...identity.matchAll(/export const (?:authRoutes|workspaceRoutes)\s*=\s*\[([^\]]+)\]/g),
    ...identity.matchAll(/export type Destination\s*=([^;]+);/g)].flatMap((match) => [...match[1].matchAll(/"([^"]+)"/g)].map((item) => item[1]));
  const declared = [...(app || '').matchAll(/<Route\s+path=["']([^"']+)["']/g)].map((match) => match[1]);
  if (!declared.length || !productPages.length || !identityPages.length) fail('route coverage extraction found an empty source inventory');
  for (const sourceRoute of declared) {
    if (!routes.some((r) => r.surface === 'productionFrontend' && r.pattern === sourceRoute && r.screenId && r.addressable && ['PAGE','CALLBACK','WILDCARD'].includes(r.routeType))) {
      fail(`missing canonical production route ${sourceRoute}`);
    }
  }
  for (const route of routes.filter((r) => r.surface === 'productionFrontend' && ['PAGE','CALLBACK','WILDCARD'].includes(r.routeType))) {
    if (!declared.includes(route.pattern)) fail(`${route.id} canonical production route is absent from App.tsx`);
  }
  for (const page of new Set([...productPages, ...identityPages])) {
    if (!routes.some((r) => r.surface === 'prototype' && r.pattern === `#product/${page}` && r.routeType === 'PAGE' && r.screenId)) {
      fail(`missing canonical prototype page #product/${page}`);
    }
  }
  // These are routing contracts with handler source rather than literal React Router declarations.
  for (const [pattern, kind] of [
    ['#product','REDIRECT'], ['#product/<unknown-or-invalid>','FALLBACK'],
    ['#product/triage/:prId','DEEP_LINK'], ['#product/:page/task/:taskId','DEEP_LINK'],
    ['#product/triage/:prId/task/:taskId','DEEP_LINK']
  ]) {
    if (!routes.some((r) => r.surface === 'prototype' && r.pattern === pattern && r.routeType === kind && r.screenId)) fail(`missing prototype routing contract ${pattern}`);
  }
}

let counts = {};
try {
  const registry = loadCanonical();
  check(registry.metadata, schema('metadata.schema.json'), 'metadata');
  for (const [group, kind] of Object.entries({
    screens: 'screen', capabilities: 'capability', interactions: 'interaction',
    decisions: 'decision', gaps: 'gap', routes: 'route', uiAssets: 'ui-asset'
  })) {
    counts[group] = registry[group].length;
    registry[group].forEach((record) => check(record, schema(`${kind}.schema.json`), record.id || group));
  }
  if (!errors.length) semantic(registry);
} catch (error) {
  fail(`Registry validation failed: ${error.message}`);
}
if (!errors.length) {
  const result = spawnSync(process.execPath, [path.join(registryDir, 'scripts/generate.mjs'), '--check'], { encoding: 'utf8' });
  if (result.status !== 0) fail(`generated Markdown validation failed: ${(result.stderr || result.stdout || '').trim()}`);
}
console.log(JSON.stringify({ ok: !errors.length, counts, errors, warnings }, null, 2));
process.exitCode = errors.length ? 1 : 0;
