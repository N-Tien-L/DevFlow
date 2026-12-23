#!/usr/bin/env node
/**
 * Token-efficient query CLI for the DevFlow Product Registry.
 * Uses Node built-ins only. Reads docs/product-registry/data/*.json.
 *
 * Examples:
 *   node docs/product-registry/scripts/query.mjs --module auth
 *   node docs/product-registry/scripts/query.mjs --screen SCR-AUTH-001
 *   node docs/product-registry/scripts/query.mjs --search "task detail"
 *   node docs/product-registry/scripts/query.mjs --missing prototype
 *   node docs/product-registry/scripts/query.mjs --action REUSE
 *   node docs/product-registry/scripts/query.mjs --unverified
 *   node docs/product-registry/scripts/query.mjs --gaps P0
 * Add --json for machine-readable output. Add --full to include record details.
 */
import { loadRegistry } from './lib.mjs';

const registry = loadRegistry();
const { metadata, screens, capabilities, interactions, decisions, gaps, uiAssets, routes } = registry;
const args = process.argv.slice(2);
const flag = (name) => args.includes(name);
const value = (name) => {
  const i = args.indexOf(name);
  return i >= 0 ? args[i + 1] : undefined;
};
const json = flag('--json');
const full = flag('--full');
const requestedLimit = Number(value('--limit') || 20);
const limit = Number.isSafeInteger(requestedLimit) && requestedLimit > 0 ? requestedLimit : 20;

const SURFACES = ['backend', 'productionFrontend', 'frontendDemo', 'gallery', 'prototype'];
const normalizeSurface = (v) => ({
  backend: 'backend', prod: 'productionFrontend', production: 'productionFrontend',
  productionfrontend: 'productionFrontend', frontenddemo: 'frontendDemo', demo: 'frontendDemo',
  gallery: 'gallery', prototype: 'prototype', proto: 'prototype'
}[String(v || '').toLowerCase()] || v);

const capSurface = (c, surface) => ({
  backend: c.backendImplementation,
  productionFrontend: c.productionFrontendImplementation,
  frontendDemo: c.frontendDemoImplementation,
  gallery: c.galleryImplementation,
  prototype: c.prototypeImplementation
}[surface]);

const screenSummary = (s) => ({
  id: s.id, name: s.name, module: s.module, type: s.screenType,
  routes: {
    production: s.productionRoutes, prototype: s.prototypeRoutes,
    gallery: s.galleryRoutes, demo: s.frontendDemoRoutes
  },
  status: Object.fromEntries(SURFACES.map((k) => [k, `${s.implementationBySurface[k]?.status || 'UNKNOWN'}${s.implementationBySurface[k]?.dataBinding ? '/' + s.implementationBySurface[k].dataBinding : ''}`])),
  design: s.designStatus, verification: s.verificationStatus, nextAction: s.nextAction,
  notes: s.notes
});
const capSummary = (c) => ({
  id: c.id, name: c.name, module: c.module,
  status: {
    backend: c.backendImplementation.status,
    productionFrontend: c.productionFrontendImplementation.status,
    frontendDemo: c.frontendDemoImplementation.status,
    gallery: c.galleryImplementation.status,
    prototype: c.prototypeImplementation.status
  },
  screens: c.screenIds, interactions: c.interactionIds,
  nextAction: c.nextAction, verification: c.verificationStatus,
  limitations: c.knownLimitations
});
const interSummary = (i) => ({
  id: i.id, label: i.label, capability: i.capabilityId, screen: i.screenId,
  status: Object.fromEntries(SURFACES.filter((k) => i.implementationBySurface[k]).map((k) => [k, `${i.implementationBySurface[k].status}/${i.implementationBySurface[k].dataBinding}`])),
  dataSource: i.connectedDataSource,
  implementedStates: i.implementedStates?.length || 0, missingStates: i.missingStates || [],
  verification: i.verificationStatus, nextAction: i.nextAction
});
const decisionSummary = (d) => ({
  id: d.id, title: d.title, scope: d.scope, status: d.status,
  screens: d.affectedScreenIds, drift: d.knownDeviations
});
const gapSummary = (g) => ({
  id: g.id, priority: g.priority, title: g.title, module: g.module,
  status: g.currentStatus, nextAction: g.recommendedNextAction,
  restrictedDemo: g.restrictedDemo, screens: g.relatedScreenIds,
  capabilities: g.relatedCapabilityIds, reusable: Object.keys(g.existingReusableImplementation || {}),
  acceptanceCriteria: g.acceptanceCriteria, verification: g.verificationRequirement
});

const matches = (text, q) => String(text || '').toLowerCase().includes(q.toLowerCase());

// A query can write more than a pipe buffer, even when the result is one JSON object.
async function finish() {
  await new Promise((resolve) => process.stdout.write('', resolve));
  process.exit(0);
}

let result = { query: args.join(' '), kind: null, items: [] };

if (flag('--help') || args.length === 0) {
  console.log(`Usage: node docs/product-registry/scripts/query.mjs <query> [--json] [--full] [--limit N]

Queries:
  --module <name>         screens, capabilities and gaps for a module (e.g. auth, board, task, workspace, notification, gitci, ai, shell, dashboard, search, realtime, accessibility, internationalization, platform)
  --screen <SCR-ID>       full screen record plus related capabilities, interactions, decisions, gaps
  --capability <CAP-ID>   full capability record plus screens/interactions/gaps
  --interaction <INT-ID>  full interaction record
  --decision <DEC-ID>     full decision record
  --gap <GAP-ID>          full gap record
  --search "<text>"       search ids, names, descriptions, labels, notes across all records
  --missing <surface>     records with NOT_IMPLEMENTED on surface: backend | productionFrontend (prod) | frontendDemo | gallery | prototype
  --action <ACTION>       records with nextAction: PRESERVE REUSE RESTORE CONNECT MERGE EXTEND ALIGN NEW DEFER INVESTIGATE
  --unverified            records not RUNTIME_VERIFIED/TEST_PASSED or gaps needing reverification
  --gaps <P0|P1|P2|P3>   gaps filtered by priority (add --open to exclude DEFERRED)
  --stats                 registry counts and baseline
  --gallery-ready         assets with a Gallery preview
  --reusable              shared assets and reuse candidates
  --not-applied           Gallery assets absent from the related prototype
  --prototype-gaps        open full-product parity gaps
  --business-mismatch     capabilities with confirmed mismatch
  --migration-ready      capabilities cleared for migration
  --migration-blocked    capabilities with recorded migration blockers
  --design-drift         known implementation deviations
  --needs-approval       decisions pending owner review
  --stale-evidence       records flagged with historical evidence drift
Use --module <name> with delivery queries for targeted results.
Options: --json  --full  --limit N`);
  await finish();
}

if (flag('--stats')) {
  const count = (arr, fn) => arr.reduce((m, x) => { const k = fn(x); m[k] = (m[k] || 0) + 1; return m; }, {});
  result = {
    kind: 'stats', baseline: Object.fromEntries(
      ['branch','head','originDevelop','mergeBase','ahead','behind','capturedAt'].map((key) => [key, metadata.baseline[key]])
    ),
    counts: { screens: screens.length, capabilities: capabilities.length, interactions: interactions.length, decisions: decisions.length, gaps: gaps.length, routes: routes.length, uiAssets: uiAssets.length },
    screenProduction: count(screens, (s) => s.implementationBySurface.productionFrontend?.status),
    screenPrototype: count(screens, (s) => s.implementationBySurface.prototype?.status),
    capabilityBackend: count(capabilities, (c) => c.backendImplementation.status),
    capabilityProduction: count(capabilities, (c) => c.productionFrontendImplementation.status),
    capabilityPrototype: count(capabilities, (c) => c.prototypeImplementation.status),
    interactionPrototype: count(interactions, (i) => i.implementationBySurface.prototype?.status),
    decisions: count(decisions, (d) => d.status),
    gaps: count(gaps, (g) => g.currentStatus),
    fullProductGaps: count(gaps.filter((g) => !g.restrictedDemo), (g) => g.currentStatus),
    verification: count([...screens, ...capabilities, ...interactions], (record) => record.verificationStatus),
    parity: count(capabilities, (cap) => cap.delivery.businessParity),
    migration: count(capabilities, (cap) => cap.delivery.migrationReadiness),
    galleryAssets: count(uiAssets, (asset) => asset.galleryReadiness)
  };
  if (json) console.log(JSON.stringify(result, null, 2));
  else {
    console.log(`Screens ${screens.length} · Capabilities ${capabilities.length} · Interactions ${interactions.length} · Decisions ${decisions.length} · Gaps ${gaps.length} · UI assets ${uiAssets.length}`);
    console.log(`Baseline: ${metadata.baseline.branch} @ ${metadata.baseline.head.slice(0, 7)} vs origin/develop ${metadata.baseline.originDevelop.slice(0, 7)} (${metadata.baseline.ahead} ahead / ${metadata.baseline.behind} behind)`);
    console.log('Screen production:', JSON.stringify(result.screenProduction));
    console.log('Screen prototype:', JSON.stringify(result.screenPrototype));
    console.log('Capability backend:', JSON.stringify(result.capabilityBackend));
    console.log('Capability production:', JSON.stringify(result.capabilityProduction));
    console.log('Capability prototype:', JSON.stringify(result.capabilityPrototype));
    console.log('Interaction prototype:', JSON.stringify(result.interactionPrototype));
    console.log('Decisions:', JSON.stringify(result.decisions));
    console.log('Gaps:', JSON.stringify(result.gaps));
    console.log('Migration:', JSON.stringify(result.migration));
    console.log('Verification:', JSON.stringify(result.verification));
  }
  await finish();
}

const moduleQ = value('--module');
const screenId = value('--screen');
const capId = value('--capability');
const intId = value('--interaction');
const decId = value('--decision');
const gapId = value('--gap');
const searchQ = value('--search');
const missingSurfaceRaw = value('--missing');
const actionQ = value('--action');
const gapsPriority = value('--gaps');
const unverified = flag('--unverified');

const deliveryQueries = {
  '--gallery-ready': [uiAssets, (a) => a.galleryReadiness === 'GALLERY_READY'],
  '--reusable': [uiAssets, (a) => ['SHARED','REUSABLE'].includes(a.reusability)],
  '--not-applied': [uiAssets, (a) => a.prototypeUsage === 'NOT_APPLIED'],
  '--prototype-gaps': [gaps, (g) => !g.restrictedDemo && ['OPEN','PARTIALLY_RESOLVED','NEEDS_REVERIFICATION'].includes(g.currentStatus)],
  '--business-mismatch': [capabilities, (c) => c.delivery.businessParity === 'MISMATCH'],
  '--migration-ready': [capabilities, (c) => c.delivery.migrationReadiness === 'READY'],
  '--migration-blocked': [capabilities, (c) => c.delivery.migrationReadiness === 'BLOCKED'],
  '--design-drift': [decisions, (d) => d.driftStatus !== 'NOT_ASSESSED'],
  '--needs-approval': [decisions, (d) => ['NEEDS_REVIEW','PROPOSED'].includes(d.status)],
  '--stale-evidence': [[...screens, ...capabilities, ...interactions], (r) => r.verificationStatus === 'STALE_EVIDENCE']
};
const deliveryQuery = Object.keys(deliveryQueries).find(flag);
if (deliveryQuery) {
  const [records, select] = deliveryQueries[deliveryQuery];
  const screenIndex = new Map(screens.map((screen) => [screen.id, screen]));
  const matchesModule = (record) => {
    const module = moduleQ?.toLowerCase();
    return !module || record.module === module || screenIndex.get(record.screenId)?.module === module ||
      record.affectedScreenIds?.some((id) => screenIndex.get(id)?.module === module);
  };
  const matches = records.filter((record) => select(record) && matchesModule(record));
  const items = matches.slice(0, limit).map((record) => {
    if (full) return record;
    return {
      id: record.id, name: record.name || record.title || record.label,
      status: record.delivery?.migrationReadiness || (deliveryQuery === '--design-drift' ? record.driftStatus : null) || record.currentStatus || record.prototypeUsage ||
        record.status || record.verificationStatus,
      businessParity: record.delivery?.businessParity,
      blockerGapIds: record.delivery?.blockerGapIds,
      previewPatterns: record.previewPatterns,
      nextAction: record.recommendedNextAction || record.nextAction
    };
  });
  if (json) {
    console.log(JSON.stringify({ kind: deliveryQuery.slice(2), total: matches.length, items }, null, 2));
  } else {
    console.log(`# ${deliveryQuery.slice(2)} (${items.length} of ${matches.length})`);
    for (const item of items) console.log(`- ${item.id} · ${item.name || item.title || item.label} · ${item.status || item.businessParity || item.verificationStatus || item.currentStatus || item.prototypeUsage || ''}`);
  }
  await finish();
}

if (moduleQ) {
  const q = moduleQ.toLowerCase();
  const modules = new Set(screens.map((s) => s.module));
  result = {
    kind: 'module', module: moduleQ,
    known: modules.has(q),
    screens: screens.filter((s) => s.module === q).map(full ? (s) => s : screenSummary),
    capabilities: capabilities.filter((c) => c.module === q).map(full ? (c) => c : capSummary),
    interactions: interactions.filter((i) => screens.find((s) => s.id === i.screenId)?.module === q || capabilities.find((c) => c.id === i.capabilityId)?.module === q).map(full ? (i) => i : interSummary),
    decisions: decisions.filter((d) => d.affectedScreenIds.some((id) => screens.find((s) => s.id === id)?.module === q)).map(decisionSummary),
    gaps: gaps.filter((g) => g.module === q ||
      g.relatedCapabilityIds.some(id => capabilities.some(c => c.id === id && c.module === q)))
      .map(full ? g => g : gapSummary)
  };
  result.uiAssets = uiAssets.filter((asset) => asset.module === q).map((asset) => full ? asset : {
    id: asset.id, name: asset.name, prototypeUsage: asset.prototypeUsage
  });
  if (json) console.log(JSON.stringify(result, null, 2));
  else {
    result.screens = full ? result.screens.map(screenSummary) : result.screens;
    result.capabilities = full ? result.capabilities.map(capSummary) : result.capabilities;
    result.interactions = full ? result.interactions.map(interSummary) : result.interactions;
    if (!result.known) console.log(`Unknown module '${moduleQ}'. Known modules: ${[...modules].sort().join(', ')}`);
    console.log(`# Module: ${moduleQ}`);
    console.log(`\nScreens (${result.screens.length})`);
    for (const s of result.screens) console.log(`- ${s.id} · ${s.name} · prod:${s.status.productionFrontend || s.status?.productionFrontend} proto:${s.status.prototype} design:${s.design} next:${s.nextAction}`);
    console.log(`\nCapabilities (${result.capabilities.length})`);
    for (const c of result.capabilities) console.log(`- ${c.id} · ${c.name} · backend:${c.status.backend} prod:${c.status.productionFrontend} proto:${c.status.prototype} next:${c.nextAction}`);
    console.log(`\nInteractions (${result.interactions.length})`);
    for (const i of result.interactions.slice(0, limit)) console.log(`- ${i.id} · ${i.label} · proto:${i.status.prototype} prod:${i.status.productionFrontend} next:${i.nextAction}`);
    console.log(`\nDecisions (${result.decisions.length})`);
    for (const d of result.decisions) console.log(`- ${d.id} · ${d.title} · ${d.status}${d.drift.length ? ' · DRIFT' : ''}`);
    console.log(`\nGaps (${result.gaps.length})`);
    for (const g of result.gaps) console.log(`- ${g.id} [${g.priority}] ${g.title} · ${g.currentStatus} · next:${g.recommendedNextAction}${g.restrictedDemo ? ' · T-085 restricted' : ''}`);
  }
  await finish();
}

if (screenId) {
  const s = screens.find((x) => x.id === screenId);
  if (!s) { console.error(`Screen ${screenId} not found`); process.exit(2); }
  result = {
    kind: 'screen', screen: s,
    capabilities: capabilities.filter((c) => c.screenIds.includes(s.id)),
    interactions: interactions.filter((i) => i.screenId === s.id),
    decisions: decisions.filter((d) => d.affectedScreenIds.includes(s.id)),
    gaps: gaps.filter((g) => g.relatedScreenIds.includes(s.id))
  };
  if (json) console.log(JSON.stringify(result, null, 2));
  else {
    console.log(`${s.id} · ${s.name} [${s.module}/${s.screenType}]`);
    console.log(`Routes: prod=${s.productionRoutes.join(',') || '—'} proto=${s.prototypeRoutes.join(',') || '—'} gallery=${s.galleryRoutes.join(',') || '—'} demo=${s.frontendDemoRoutes.join(',') || '—'}`);
    console.log(`Design: ${s.designStatus} · Verification: ${s.verificationStatus} · Next: ${s.nextAction}`);
    console.log(`Description: ${s.description}`);
    console.log('Surfaces:');
    for (const k of SURFACES) {
      const sp = s.implementationBySurface[k];
      console.log(`  ${k}: ${sp.status}/${sp.dataBinding} · ${sp.evidence.map((e) => `${e.ref}:${e.path}`).join(', ') || sp.note || '—'}`);
    }
    console.log(`Capabilities: ${result.capabilities.map((c) => `${c.id} (${c.name})`).join('; ') || '—'}`);
    console.log(`Interactions: ${result.interactions.map((i) => `${i.id} (${i.label})`).join('; ') || '—'}`);
    console.log(`Decisions: ${result.decisions.map((d) => `${d.id} ${d.status}`).join('; ') || '—'}`);
    console.log(`Gaps: ${result.gaps.map((g) => `${g.id}[${g.priority}:${g.currentStatus}]`).join(', ') || '—'}`);
    if (s.notes) console.log(`Notes: ${s.notes}`);
  }
  await finish();
}

if (capId) {
  const c = capabilities.find((x) => x.id === capId);
  if (!c) { console.error(`Capability ${capId} not found`); process.exit(2); }
  result = {
    kind: 'capability', capability: c,
    screens: screens.filter((s) => c.screenIds.includes(s.id)).map(screenSummary),
    interactions: interactions.filter((i) => i.capabilityId === c.id).map(full ? (i) => i : interSummary),
    gaps: gaps.filter((g) => g.relatedCapabilityIds.includes(c.id)).map(gapSummary)
  };
  if (json) console.log(JSON.stringify(result, null, 2));
  else {
    console.log(`${c.id} · ${c.name} [${c.module}]`);
    console.log(`backend:${c.backendImplementation.status} prod:${c.productionFrontendImplementation.status} demo:${c.frontendDemoImplementation.status} gallery:${c.galleryImplementation.status} prototype:${c.prototypeImplementation.status}`);
    console.log(`Next: ${c.nextAction} · Verification: ${c.verificationStatus}`);
    console.log(`Description: ${c.description}`);
    console.log(`Limitations: ${c.knownLimitations.join('; ') || '—'}`);
    console.log(`Screens: ${result.screens.map((s) => `${s.id} ${s.name}`).join('; ') || '—'}`);
    console.log(`Interactions: ${result.interactions.map((i) => `${i.id} ${i.label} [proto:${i.status.prototype}, prod:${i.status.productionFrontend}]`).join('; ') || '—'}`);
    console.log(`Gaps: ${result.gaps.map((g) => `${g.id}[${g.priority}:${g.status}]`).join(', ')}`);
  }
  await finish();
}

if (intId) {
  const it = interactions.find((x) => x.id === intId);
  if (!it) { console.error(`Interaction ${intId} not found`); process.exit(2); }
  if (json) console.log(JSON.stringify(it, null, 2));
  else {
    console.log(`${it.id} · ${it.label} [${it.capabilityId} @ ${it.screenId}]`);
    console.log(`Trigger: ${it.trigger}`);
    console.log(`State: ${it.sourceState}`);
    console.log(`Expected: ${it.expectedResult}`);
    console.log(`Data source: ${it.connectedDataSource} · Verification: ${it.verificationStatus} · Next: ${it.nextAction}`);
    for (const k of SURFACES) {
      const sp = it.implementationBySurface[k];
      if (!sp) continue;
      console.log(`  ${k}: ${sp.status}/${sp.dataBinding}${sp.note ? ' · ' + sp.note : ''}`);
    }
    console.log(`Implemented states: ${it.implementedStates.join('; ') || '—'}`);
    console.log(`Missing states: ${it.missingStates.join('; ') || '—'}`);
    console.log(`Error handling: ${it.errorHandling} · Keyboard: ${it.keyboardSupport} · Mobile: ${it.mobileSupport}`);
  }
  await finish();
}

if (decId) {
  const d = decisions.find((x) => x.id === decId);
  if (!d) { console.error(`Decision ${decId} not found`); process.exit(2); }
  if (json) console.log(JSON.stringify(d, null, 2));
  else {
    console.log(`${d.id} · ${d.title} [${d.status}]`);
    console.log(`Scope: ${d.scope}`);
    console.log(`Selected: ${d.selectedDesign}`);
    console.log(`Approval evidence: ${d.approvalEvidence.map((e) => `${e.ref}:${e.path}`).join(', ') || '—'}`);
    console.log(`Deviation/DRIFT: ${d.knownDeviations.join('; ') || '—'}`);
    console.log(`Affected screens: ${d.affectedScreenIds.join(', ')}`);
  }
  await finish();
}

if (gapId) {
  const g = gaps.find((x) => x.id === gapId);
  if (!g) { console.error(`Gap ${gapId} not found`); process.exit(2); }
  if (json) console.log(JSON.stringify(g, null, 2));
  else {
    console.log(`${g.id} [${g.priority}] ${g.title} · ${g.currentStatus} · next:${g.recommendedNextAction}${g.restrictedDemo ? ' · RESTRICTED DEMO T-085' : ''}`);
    console.log(`Finding: ${g.originalFinding}`);
    console.log(`Reusable: ${Object.entries(g.existingReusableImplementation || {}).map(([k, v]) => `${k}:${v}`).join('; ') || '—'}`);
    console.log(`Acceptance: ${g.acceptanceCriteria}`);
    console.log(`Verification: ${g.verificationRequirement}`);
    console.log(`Screens: ${g.relatedScreenIds.join(', ')} · Caps: ${g.relatedCapabilityIds.join(', ')}`);
  }
  await finish();
}

if (searchQ) {
  const q = searchQ.toLowerCase();
  const rScreens = screens.filter((s) => matches([s.id, s.name, s.description, s.notes, s.module, ...s.components, ...s.entryPoints].join(' '), q));
  const rCaps = capabilities.filter((c) => matches([c.id, c.name, c.description, c.module, ...c.knownLimitations, ...c.apiContracts].join(' '), q));
  const rInts = interactions.filter((i) => matches([i.id, i.label, i.trigger, i.expectedResult, i.sourceState, ...(i.missingStates || [])].join(' '), q));
  const rDecs = decisions.filter((d) => matches([d.id, d.title, d.scope, d.selectedDesign, ...d.knownDeviations].join(' '), q));
  const rGaps = gaps.filter((g) => matches([g.id, g.title, g.originalFinding, g.acceptanceCriteria, g.module].join(' '), q));
  result = {
    kind: 'search', query: searchQ,
    screens: rScreens.map(full ? (s) => s : screenSummary),
    capabilities: rCaps.map(full ? (c) => c : capSummary),
    interactions: rInts.map(full ? (i) => i : interSummary),
    decisions: rDecs.map(decisionSummary), gaps: rGaps.map(gapSummary)
  };
  if (json) console.log(JSON.stringify(result, null, 2));
  else {
    console.log(`# Search "${searchQ}"`);
    console.log(`Screens (${rScreens.length}): ${rScreens.map((s) => `${s.id} ${s.name}`).join('; ') || '—'}`);
    console.log(`Capabilities (${rCaps.length}): ${rCaps.map((c) => `${c.id} ${c.name}`).join('; ') || '—'}`);
    console.log(`Interactions (${rInts.length}): ${rInts.map((i) => `${i.id} ${i.label}`).join('; ') || '—'}`);
    console.log(`Decisions (${rDecs.length}): ${rDecs.map((d) => `${d.id} ${d.title}`).join('; ') || '—'}`);
    console.log(`Gaps (${rGaps.length}): ${rGaps.map((g) => `${g.id} ${g.title}`).join('; ') || '—'}`);
  }
  await finish();
}

if (missingSurfaceRaw) {
  const surface = normalizeSurface(missingSurfaceRaw);
  if (!SURFACES.includes(surface)) { console.error(`Unknown surface '${missingSurfaceRaw}'. Use: backend, productionFrontend, frontendDemo, gallery, prototype`); process.exit(2); }
  const missScreens = screens.filter((s) => s.implementationBySurface[surface]?.status === 'NOT_IMPLEMENTED');
  const missCaps = capabilities.filter((c) => capSurface(c, surface)?.status === 'NOT_IMPLEMENTED');
  const missInts = interactions.filter((i) => i.implementationBySurface[surface]?.status === 'NOT_IMPLEMENTED');
  result = {
    kind: 'missing', surface,
    screens: missScreens.map(screenSummary),
    capabilities: missCaps.map(capSummary),
    interactions: missInts.map(interSummary),
    note: 'Only records explicitly marked NOT_IMPLEMENTED on that surface. NOT_APPLICABLE and PARTIAL are excluded; query with --action or full records for partial work.'
  };
  if (json) console.log(JSON.stringify(result, null, 2));
  else {
    console.log(`# Missing on surface: ${surface} (NOT_IMPLEMENTED only)`);
    console.log(`Screens (${missScreens.length}): ${missScreens.map((s) => `${s.id} ${s.name}`).join('; ') || '—'}`);
    console.log(`Capabilities (${missCaps.length}): ${missCaps.map((c) => `${c.id} ${c.name}`).join('; ') || '—'}`);
    console.log(`Interactions (${missInts.length}): ${missInts.map((i) => `${i.id} ${i.label}`).join('; ') || '—'}`);
  }
  await finish();
}

if (actionQ) {
  const a = actionQ.toUpperCase();
  const rScreens = screens.filter((s) => s.nextAction === a);
  const rCaps = capabilities.filter((c) => c.nextAction === a);
  const rInts = interactions.filter((i) => i.nextAction === a);
  const rGaps = gaps.filter((g) => g.recommendedNextAction === a);
  result = {
    kind: 'action', action: a,
    screens: rScreens.map(screenSummary), capabilities: rCaps.map(capSummary),
    interactions: rInts.map(interSummary), gaps: rGaps.map(gapSummary)
  };
  if (json) console.log(JSON.stringify(result, null, 2));
  else {
    console.log(`# Next action: ${a}`);
    console.log(`Screens (${rScreens.length}): ${rScreens.map((s) => `${s.id} ${s.name}`).join('; ') || '—'}`);
    console.log(`Capabilities (${rCaps.length}): ${rCaps.map((c) => `${c.id} ${c.name}`).join('; ') || '—'}`);
    console.log(`Interactions (${rInts.length}): ${rInts.map((i) => `${i.id} ${i.label}`).join('; ') || '—'}`);
    console.log(`Gaps (${rGaps.length}): ${rGaps.map((g) => `${g.id} ${g.title}`).join('; ') || '—'}`);
  }
  await finish();
}

if (unverified) {
  const notFinal = new Set(['NOT_VERIFIED', 'SOURCE_VERIFIED', 'TEST_EXISTS', 'STALE_EVIDENCE', 'FAILED']);
  const rScreens = screens.filter((s) => notFinal.has(s.verificationStatus) || Object.values(s.implementationBySurface).some((sp) => sp.status === 'UNKNOWN'));
  const rCaps = capabilities.filter((c) => notFinal.has(c.verificationStatus) || ['backendImplementation', 'productionFrontendImplementation', 'frontendDemoImplementation', 'galleryImplementation', 'prototypeImplementation'].some((k) => c[k].status === 'UNKNOWN'));
  const rInts = interactions.filter((i) => notFinal.has(i.verificationStatus));
  const rGaps = gaps.filter((g) => g.currentStatus === 'NEEDS_REVERIFICATION' || g.currentEvidence?.some((e) => /NOT_VERIFIED/.test(e.note || '')));
  result = {
    kind: 'unverified',
    screens: rScreens.map(screenSummary), capabilities: rCaps.map(capSummary), interactions: rInts.map(interSummary), gaps: rGaps.map(gapSummary),
    note: 'Includes SOURCE_VERIFIED (source inspected, not runtime/test verified) and NOT_VERIFIED/STALE_EVIDENCE/FAILED. RUNTIME_VERIFIED/TEST_PASSED records with deferred owner decisions remain in gaps.'
  };
  if (json) console.log(JSON.stringify(result, null, 2));
  else {
    console.log('# Unverified / source-only items');
    console.log(`Screens (${rScreens.length}): ${rScreens.map((s) => `${s.id}[${s.verification}]`).join('; ') || '—'}`);
    console.log(`Capabilities (${rCaps.length}): ${rCaps.map((c) => `${c.id}[${c.verification}]`).join('; ') || '—'}`);
    console.log(`Interactions (${rInts.length}): ${rInts.map((i) => `${i.id}[${i.verification}]`).join('; ') || '—'}`);
    console.log(`Gaps needing reverification (${rGaps.length}): ${rGaps.map((g) => `${g.id}[${g.currentStatus}]`).join('; ') || '—'}`);
  }
  await finish();
}

if (gapsPriority) {
  const p = gapsPriority.toUpperCase();
  const openOnly = flag('--open');
  const list = gaps.filter((g) => g.priority === p && (!openOnly || (g.currentStatus !== 'DEFERRED' && g.currentStatus !== 'RESOLVED')));
  result = {
    kind: 'gaps', priority: p, openOnly,
    gaps: list.map(gapSummary),
    note: 'GAP-058 is included if matching priority but flagged restrictedDemo=true; filter it out for full-product backlog.'
  };
  if (json) console.log(JSON.stringify(result, null, 2));
  else {
    console.log(`# Gaps ${p}${openOnly ? ' (excluding DEFERRED/RESOLVED)' : ''}: ${list.length}`);
    for (const g of list) console.log(`- ${g.id} · ${g.title} · ${g.currentStatus} · next:${g.recommendedNextAction}${g.restrictedDemo ? ' · T-085 restricted' : ''} · screens:${g.relatedScreenIds.join(',') || '—'}`);
  }
  await finish();
}

console.error(`Unknown query. Run with --help for usage.`);
process.exit(2);
