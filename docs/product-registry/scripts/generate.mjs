#!/usr/bin/env node
/**
 * Deterministic Markdown generator for the DevFlow Product Registry.
 * Canonical data lives in docs/product-registry/data/*.json.
 * Running twice produces byte-identical output. Never mutates JSON.
 */
import fs from 'node:fs';
import path from 'node:path';
import {
  registryDir, loadRegistry, mdEscape, statusCell, linkList, generatedBanner, dataFiles
} from './lib.mjs';

const registry = loadRegistry();
const { metadata, screens, capabilities, interactions, decisions, gaps } = registry;

const surfaces = ['backend', 'productionFrontend', 'frontendDemo', 'gallery', 'prototype'];
const S = Object.fromEntries(screens.map((s) => [s.id, s]));
const C = Object.fromEntries(capabilities.map((c) => [c.id, c]));
const D = Object.fromEntries(decisions.map((d) => [d.id, d]));

const evList = (v) => Array.isArray(v) ? v : [];
const statusOf = (x) => x?.status || 'UNKNOWN';
const countsBy = (records, fn) => records.reduce((acc, r) => {
  const k = fn(r) || 'UNKNOWN';
  acc[k] = (acc[k] || 0) + 1;
  return acc;
}, {});
const table = (headers, rows) => {
  const out = [`| ${headers.join(' | ')} |`, `|${headers.map(() => '---').join('|')}|`];
  for (const r of rows) out.push(`| ${r.map((c) => mdEscape(c)).join(' | ')} |`);
  return out.join('\n');
};
const surfaceLabel = (key) => ({
  backend: 'Backend', productionFrontend: 'Production FE', frontendDemo: 'Frontend demo', gallery: 'Gallery', prototype: 'Prototype', wireframes: 'Wireframes'
}[key] || key);

const routesOf = (s, field) => (s[field] && s[field].length ? s[field].join('<br>') : '—');
const routeList = (s) => [
  ...s.productionRoutes.map((r) => `prod: \`${r}\``),
  ...s.prototypeRoutes.map((r) => `proto: \`${r}\``),
  ...s.galleryRoutes.map((r) => `gallery: \`${r}\``),
  ...s.frontendDemoRoutes.map((r) => `demo: \`${r}\``)
].join('<br>') || '—';

const files = {};

// ---------------------------------------------------------------------------
// PRODUCT_MAP.md
// ---------------------------------------------------------------------------
{
  const implCounts = countsBy(screens, (s) => s.implementationBySurface.productionFrontend?.status);
  const protoCounts = countsBy(screens, (s) => s.implementationBySurface.prototype?.status);
  const designCounts = countsBy(screens, (s) => s.designStatus);
  const verCounts = countsBy(screens, (s) => s.verificationStatus);
  const actionCounts = countsBy(screens, (s) => s.nextAction);
  const capCounts = countsBy(capabilities, (c) => c.productionFrontendImplementation?.status);
  const intCounts = countsBy(interactions, (i) => i.implementationBySurface.prototype?.status);
  const gapCounts = countsBy(gaps, (g) => g.currentStatus);
  const priCounts = countsBy(gaps, (g) => g.priority);
  const byModule = [...new Set(screens.map((s) => s.module))].sort().map((m) => {
    const list = screens.filter((s) => s.module === m);
    return [m, String(list.length), String(list.filter((s) => s.implementationBySurface.productionFrontend?.status === 'IMPLEMENTED').length), String(list.filter((s) => s.implementationBySurface.prototype?.status === 'IMPLEMENTED' || s.implementationBySurface.prototype?.status === 'PARTIAL').length), String(list.filter((s) => s.nextAction).join('').length ? countsBy(list, (s) => s.nextAction) && Object.entries(countsBy(list, (s) => s.nextAction)).map(([k, v]) => `${k}:${v}`).join(' ') : '')];
  });
  files['PRODUCT_MAP.md'] = `${generatedBanner('screens')}
# DevFlow Product Map

> Canonical map of logical screens, capabilities and gaps across production, demo, gallery and prototype. Source of truth is the JSON under \`docs/product-registry/data/\`. Authority hierarchy and baseline: see [README.md](README.md) and [VERIFICATION_REPORT.md](VERIFICATION_REPORT.md).

## Baseline

| Field | Value |
|---|---|
| Captured at | ${mdEscape(metadata.baseline.capturedAt)} |
| Branch | \`${mdEscape(metadata.baseline.branch)}\` |
| HEAD | \`${mdEscape(metadata.baseline.head)}\` |
| origin/develop | \`${mdEscape(metadata.baseline.originDevelop)}\` |
| Merge base | \`${mdEscape(metadata.baseline.mergeBase)}\` |
| Ahead / Behind | ${metadata.baseline.ahead} / ${metadata.baseline.behind} |
| Working tree | ${metadata.baseline.workingTreeDirty ? `${metadata.baseline.statusCounts.modified} modified, ${metadata.baseline.statusCounts.untracked} untracked` : 'clean'} |

## Totals

| Registry | Records |
|---|---:|
| Logical screens | ${screens.length} |
| Capabilities | ${capabilities.length} |
| Interactions | ${interactions.length} |
| Design decisions | ${decisions.length} |
| Gaps (incl. GAP-058 restricted demo) | ${gaps.length} |

## Screen inventory by module

${table(['Module', 'Screens', 'Production FE implemented', 'Prototype implemented/partial', 'Next actions'], byModule)}

## Status distribution

### Screens — production frontend

${table(['Status', 'Count'], Object.entries(implCounts).sort())}

### Screens — prototype

${table(['Status', 'Count'], Object.entries(protoCounts).sort())}

### Screens — design / verification / next action

${table(['Dimension', 'Distribution'], [
  ['Design', Object.entries(designCounts).sort().map(([k, v]) => `${k}: ${v}`).join(', ') || '—'],
  ['Verification', Object.entries(verCounts).sort().map(([k, v]) => `${k}: ${v}`).join(', ') || '—'],
  ['Next action', Object.entries(actionCounts).sort().map(([k, v]) => `${k}: ${v}`).join(', ') || '—']
])}

### Capabilities — production frontend

${table(['Status', 'Count'], Object.entries(capCounts).sort())}

### Interactions — prototype surface

${table(['Status', 'Count'], Object.entries(intCounts).sort())}

### Gaps — lifecycle and priority

${table(['Dimension', 'Distribution'], [
  ['Lifecycle', Object.entries(gapCounts).sort().map(([k, v]) => `${k}: ${v}`).join(', ')],
  ['Priority', Object.entries(priCounts).sort().map(([k, v]) => `${k}: ${v}`).join(', ')]
])}

## Surface legend

| Surface | Meaning |
|---|---|
| \`backend\` | Controllers/DTO/services/tests on \`origin/develop\` — functional baseline for capability and contracts |
| \`productionFrontend\` | \`frontend/src/\` on \`origin/develop\` — baseline for implemented product UI |
| \`frontendDemo\` | \`frontend/demo/\` on \`origin/develop\` — local preview with in-memory fixture API |
| \`gallery\` | \`docs/component-gallery/src/\` components, variants and library samples (not product screens) |
| \`prototype\` | \`docs/component-gallery/src/product/\` review surface at \`#product\`, mostly in-memory fixtures |
| \`wireframes\` / design alternatives | Historical reference unless an explicit approved decision says otherwise |

## Where to look next

- [SCREEN_REGISTRY.md](SCREEN_REGISTRY.md) — every logical screen, route and surface status.
- [FEATURE_REGISTRY.md](FEATURE_REGISTRY.md) — capabilities by module and implementation surface.
- [INTERACTION_REGISTRY.md](INTERACTION_REGISTRY.md) — business interactions, state, data binding and gaps in behavior.
- [DESIGN_DECISIONS.md](DESIGN_DECISIONS.md) — approved/proposed/needs-review decisions and design drift.
- [IMPLEMENTATION_MATRIX.md](IMPLEMENTATION_MATRIX.md) — route coverage matrix and surface mapping.
- [GAP_BACKLOG.md](GAP_BACKLOG.md) — GAP-001..GAP-060 lifecycle, with T-085 split out.
`;
}

// ---------------------------------------------------------------------------
// SCREEN_REGISTRY.md
// ---------------------------------------------------------------------------
{
  const rows = screens.map((s) => [
    s.id, s.name, s.module, s.screenType,
    s.productionRoutes.join('<br>') || '—', s.prototypeRoutes.join('<br>') || '—',
    surfaceLabel('productionFrontend') + ': ' + statusCell(s.implementationBySurface.productionFrontend) +
      '<br>' + surfaceLabel('prototype') + ': ' + statusCell(s.implementationBySurface.prototype) +
      '<br>' + surfaceLabel('backend') + ': ' + statusCell(s.implementationBySurface.backend),
    Object.entries(s.implementationBySurface).filter(([, v]) => v && v.status && v.status !== 'NOT_APPLICABLE').map(([k, v]) => `${k}:${v.status}`).join(', ') || '—',
    s.designStatus, s.verificationStatus, s.nextAction
  ]);
  const details = screens.map((s) => {
    const implRows = Object.entries(s.implementationBySurface).map(([k, v]) => [
      k, statusCell(v), evList(v.evidence).map((e) => `${e.ref}: ${e.path}${e.note ? ` (${e.note})` : ''}`).join('; ') || (v.note || '—')
    ]);
    return `### ${s.id} · ${mdEscape(s.name)}

- **Module:** ${s.module} · **Type:** ${s.screenType} · **Parent:** ${s.parentScreenId || '—'}
- **Description:** ${mdEscape(s.description)}
- **Routes:** ${routeList(s)}
- **Sources:** ${s.sourceFiles.map((f) => '`' + f + '`').join(', ') || '—'}
- **Components:** ${s.components.join(', ') || '—'}
- **Entry points:** ${s.entryPoints.join('; ') || '—'}
- **Wireframes:** ${s.wireframeReferences.join('; ') || '—'}
- **Design references:** ${s.designReferences.join('; ') || '—'}
- **Capabilities:** ${s.relatedCapabilityIds.join(', ') || '—'}
- **Interactions:** ${s.relatedInteractionIds.join(', ') || '—'}
- **Decisions:** ${s.relatedDecisionIds.join(', ') || '—'}
- **Verification:** ${s.verificationStatus} · **Design:** ${s.designStatus} · **Next action:** ${s.nextAction} · **Confidence:** ${s.confidence}
- **Notes:** ${mdEscape(s.notes) || '—'}

${table(['Surface', 'Status · data', 'Evidence / note'], implRows)}

**Evidence:** ${s.evidence.map((e) => `${e.ref}:${e.path}`).join(', ')}
`;
  });
  files['SCREEN_REGISTRY.md'] = `${generatedBanner('screens')}
# Screen Registry

> **${screens.length} logical screens.** A logical screen is counted once even when it has multiple routes or implementations (e.g. Board workspace across production /boards/:boardId and prototype #product/board). Route variants, modals, dialogs, drawers, steps and historical design surfaces are recorded explicitly.

## Summary table

${table(['ID', 'Name', 'Module', 'Type', 'Production routes', 'Prototype routes', 'Surface status', 'Non-NA surfaces', 'Design', 'Verification', 'Next'], rows)}

## Screen records

${details.join('\n')}`;
}

// ---------------------------------------------------------------------------
// FEATURE_REGISTRY.md
// ---------------------------------------------------------------------------
{
  const summaryRows = capabilities.map((c) => [
    c.id, c.module, c.name,
    c.backendImplementation?.status, c.productionFrontendImplementation?.status,
    c.frontendDemoImplementation?.status, c.galleryImplementation?.status, c.prototypeImplementation?.status,
    c.screenIds.length, c.interactionIds.length, c.nextAction, c.verificationStatus
  ]);
  const details = capabilities.map((c) => {
    const implRows = [
      ['backend', c.backendImplementation], ['productionFrontend', c.productionFrontendImplementation],
      ['frontendDemo', c.frontendDemoImplementation], ['gallery', c.galleryImplementation],
      ['prototype', c.prototypeImplementation]
    ].map(([k, v]) => [k, statusCell(v), evList(v?.evidence).map((e) => `${e.ref}:${e.path}`).join('; ') || v?.note || '—']);
    return `### ${c.id} · ${mdEscape(c.name)}

- **Module:** ${c.module}
- **Description:** ${mdEscape(c.description)}
- **Roles:** ${(c.userRoles || []).join(', ') || '—'}
- **Permission rules:** ${(c.permissionRules || []).join('; ') || '—'}
- **Business rules:** ${(c.businessRules || []).join('; ') || '—'}
- **Screens:** ${c.screenIds.join(', ') || '—'}
- **Interactions:** ${c.interactionIds.join(', ') || '—'}
- **API contracts:** ${(c.apiContracts || []).map((x) => '`' + x + '`').join(', ') || '—'}
- **Event contracts:** ${(c.eventContracts || []).join(', ') || '—'}
- **Specs:** ${(c.specReferences || []).join('; ') || '—'}
- **Tests:** ${(c.testReferences || []).join('; ') || '—'}
- **Known limitations:** ${(c.knownLimitations || []).join('; ') || '—'}
- **Next action:** ${c.nextAction} · **Verification:** ${c.verificationStatus}

${table(['Surface', 'Status · data', 'Evidence / note'], implRows)}

**Evidence:** ${evList(c.evidence).map((e) => `${e.ref}:${e.path}`).join(', ') || '—'}
`;
  });
  files['FEATURE_REGISTRY.md'] = `${generatedBanner('capabilities')}
# Feature / Capability Registry

> **${capabilities.length} business capabilities** grouped by module, not by endpoint or component count. Each capability records separate implementation status per surface. \`SPEC_ONLY\` means a specification exists without implementation on that surface.

## Capability matrix

${table(['ID', 'Module', 'Capability', 'Backend', 'Prod FE', 'Frontend demo', 'Gallery', 'Prototype', 'Screens', 'Interactions', 'Next', 'Verification'], summaryRows)}

## Capability records

${details.join('\n')}`;
}

// ---------------------------------------------------------------------------
// INTERACTION_REGISTRY.md
// ---------------------------------------------------------------------------
{
  const summaryRows = interactions.map((i) => [
    i.id, i.capabilityId, i.screenId, i.label,
    i.implementationBySurface.backend?.status || '—',
    i.implementationBySurface.productionFrontend?.status || '—',
    i.implementationBySurface.prototype?.status || '—',
    i.connectedDataSource,
    (i.implementedStates || []).length, (i.missingStates || []).length,
    i.verificationStatus, i.nextAction
  ]);
  const details = interactions.map((i) => {
    const implRows = Object.entries(i.implementationBySurface).map(([k, v]) => [
      k, statusCell(v), evList(v?.evidence).map((e) => `${e.ref}:${e.path}`).join('; ') || v?.note || '—'
    ]);
    return `### ${i.id} · ${mdEscape(i.label)}

- **Capability:** ${i.capabilityId} · **Screen:** ${i.screenId}
- **Trigger:** ${mdEscape(i.trigger)}
- **Preconditions:** ${(i.preconditions || []).join('; ') || '—'}
- **Allowed roles:** ${(i.allowedRoles || []).join(', ') || '—'}
- **State:** ${mdEscape(i.sourceState)} → ${mdEscape(i.expectedResult)}
- **Transition:** ${mdEscape(i.stateTransition)}
- **Navigation target:** ${i.navigationTarget || '—'}
- **Connected data source:** ${i.connectedDataSource}
- **Implemented states:** ${(i.implementedStates || []).join('; ') || '—'}
- **Missing states:** ${(i.missingStates || []).join('; ') || '—'}
- **Error handling:** ${mdEscape(i.errorHandling) || '—'}
- **Keyboard / mobile:** ${mdEscape(i.keyboardSupport)} / ${mdEscape(i.mobileSupport)}
- **Verification:** ${i.verificationStatus} · **Next action:** ${i.nextAction}

${table(['Surface', 'Status · data', 'Evidence / note'], implRows)}

**Evidence:** ${evList(i.evidence).map((e) => `${e.ref}:${e.path}`).join(', ') || '—'}
`;
  });
  files['INTERACTION_REGISTRY.md'] = `${generatedBanner('interactions')}
# Interaction Registry

> **${interactions.length} business interactions.** Presence of a button or handler does not mean the interaction is complete. Each interaction records its surface status separately and distinguishes visual-only, toast-only, mock local state, navigation to an incomplete destination, complete demo journey, API-connected and realtime-connected behavior.

## Classification

- Buttons with no handler: recorded as \`VISUAL_ONLY\`/missing states where observed.
- Handler with toast only: recorded as \`PARTIAL\` + \`LOCAL_STATE\` and noted.
- Mock state / session persistence: \`LOCAL_STATE\` or \`FIXTURE\`.
- Navigation to incomplete destination: noted in \`navigationTarget\`/\`missingStates\`.
- Full demo journey: prototype \`IMPLEMENTED\` + \`RUNTIME_VERIFIED\` with journey evidence.
- Real API / persistence / realtime: production/backend surfaces \`API_CONNECTED\`/\`REALTIME_CONNECTED\`; prototype never claimed as real API persistence.

## Interaction matrix

${table(['ID', 'Capability', 'Screen', 'Interaction', 'Backend', 'Prod FE', 'Prototype', 'Data source', 'States', 'Missing', 'Verification', 'Next'], summaryRows)}

## Interaction records

${details.join('\n')}`;
}

// ---------------------------------------------------------------------------
// DESIGN_DECISIONS.md
// ---------------------------------------------------------------------------
{
  const rows = decisions.map((d) => [d.id, d.scope, d.title, d.status, d.supersededBy || '—', d.affectedScreenIds.join(', ') || '—', d.knownDeviations.length ? 'YES' : 'no']);
  const details = decisions.map((d) => {
    const impl = Object.entries(d.currentImplementation || {}).map(([k, v]) => `  - ${k}: ${evList(v).map((e) => `${e.ref}:${e.path}`).join(', ') || '—'}`).join('\n') || '  - —';
    return `### ${d.id} · ${mdEscape(d.title)}

- **Scope:** ${mdEscape(d.scope)}
- **Status:** ${d.status}${d.supersededBy ? ` (superseded by ${d.supersededBy})` : ''}
- **Selected design:** ${mdEscape(d.selectedDesign)}
- **Alternatives:** ${d.alternatives.join('; ') || '—'}
- **Approval evidence:** ${d.approvalEvidence.length ? d.approvalEvidence.map((e) => `${e.ref}:${e.path}${e.note ? ` (${e.note})` : ''}`).join('; ') : '— (not approved)'}
- **Current implementation:**
${impl}
- **Affected screens:** ${d.affectedScreenIds.join(', ') || '—'}
- **Affected components:** ${d.affectedComponents.join(', ') || '—'}
- **Known deviations / DESIGN_DRIFT:** ${d.knownDeviations.length ? d.knownDeviations.join('; ') : '—'}
- **Evidence:** ${d.evidence.map((e) => `${e.ref}:${e.path}`).join(', ') || '—'}
- **Notes:** ${mdEscape(d.notes) || '—'}
`;
  });
  files['DESIGN_DECISIONS.md'] = `${generatedBanner('decisions')}
# Design Decisions Registry

> ${decisions.length} recorded design decisions. \`APPROVED\` is only assigned with explicit approval evidence. \`NEEDS_REVIEW\` marks decisions with source drift or missing owner confirmation; \`SUPERSEDED\` links to the selected decision. Design drift discovered against approved decisions is marked **DESIGN_DRIFT** and also tracked as gaps (GAP-059, GAP-060).

## Decision summary

${table(['ID', 'Scope', 'Decision', 'Status', 'Superseded by', 'Affected screens', 'Drift?'], rows)}

## Decision records

${details.join('\n')}`;
}

// ---------------------------------------------------------------------------
// IMPLEMENTATION_MATRIX.md
// ---------------------------------------------------------------------------
{
  const prodRoutes = [
    { route: '/login', screen: 'SCR-AUTH-001', note: 'guest gate' },
    { route: '/register', screen: 'SCR-AUTH-002', note: 'guest gate' },
    { route: '/oauth/github/callback', screen: 'SCR-AUTH-003', note: 'public callback/link' },
    { route: '/verify-email', screen: 'SCR-AUTH-004', note: 'public callback/link' },
    { route: '/forgot-password', screen: 'SCR-AUTH-005', note: 'public' },
    { route: '/reset-password', screen: 'SCR-AUTH-006', note: 'public callback/link' },
    { route: '/invitations/accept', screen: 'SCR-WORK-008', note: 'public, token held in memory' },
    { route: '/workspaces', screen: 'SCR-WORK-001', note: 'RequireAuth' },
    { route: '/workspaces/new', screen: 'SCR-WORK-002', note: 'RequireAuth' },
    { route: '/workspaces/:workspaceId/members', screen: 'SCR-WORK-003', note: 'RequireAuth' },
    { route: '/workspaces/:workspaceId/settings', screen: 'SCR-WORK-004', note: 'RequireAuth, added on develop after prototype fork' },
    { route: '/workspaces/:workspaceId/audit-logs', screen: 'SCR-WORK-005', note: 'RequireAuth, added on develop after prototype fork' },
    { route: '/account', screen: 'SCR-ACCT-001', note: 'RequireAuth' },
    { route: '/boards', screen: 'SCR-BOARD-001', note: 'RequireAuth; BoardPage initialView=list' },
    { route: '/boards/:boardId', screen: 'SCR-BOARD-002', note: 'RequireAuth; BoardPage initialView=list (Kanban/List/Timeline/Calendar switcher)' },
    { route: '/boards/:boardId/backlog', screen: 'SCR-BOARD-003', note: 'RequireAuth; BacklogSprintPage' },
    { route: '/boards/:boardId/reports', screen: 'SCR-BOARD-004', note: 'RequireAuth; BoardReportsPage' },
    { route: '/boards/:boardId/automation', screen: 'SCR-BOARD-005', note: 'RequireAuth; BoardAutomationPage' },
    { route: '/workspaces/:workspaceId/repositories', screen: 'SCR-WORK-006', note: 'RequireAuth' },
    { route: '/workspaces/:workspaceId/webhooks', screen: 'SCR-WORK-007', note: 'RequireAuth' },
    { route: '/my-tasks', screen: 'SCR-BOARD-006', note: 'RequireAuth' },
    { route: '*', screen: 'SCR-SHELL-003', note: 'Navigate DEFAULT_AFTER_LOGIN (/workspaces)' }
  ];
  const protoRoutes = [
    ['#product/dashboard', 'SCR-DASH-001', 'page + task/<id> dialog'],
    ['#product/board', 'SCR-BOARD-002', 'sample board Platform + task/<id>'],
    ['#product/mobile/board', 'SCR-BOARD-002', 'empty scope variant'],
    ['#product/studio/board', 'SCR-BOARD-002', 'empty scope variant'],
    ['#product/first-board', 'SCR-BOARD-002', 'new board variant (redirects to boards if absent)'],
    ['#product/backlog', 'SCR-BOARD-003', 'TableSection list + task/<id>'],
    ['#product/calendar', 'SCR-BOARD-002', 'Kibo month calendar + task/<id>'],
    ['#product/sprint', 'SCR-BOARD-003', 'SprintReview B + task/<id>'],
    ['#product/triage', 'SCR-GITCI-001', 'Runs list; optional /<pr> detail'],
    ['#product/triage/<pr>', 'SCR-GITCI-002', 'PR 142 failed journey / 138,139 passed detail'],
    ['#product/notifications', 'SCR-NOTIF-002', 'inbox; task links open detail'],
    ['#product/settings', 'SCR-WORK-007', '4 tabs: channels, members, repos, preferences'],
    ['#product/login', 'SCR-AUTH-001', 'identity gate'],
    ['#product/register', 'SCR-AUTH-002', 'identity gate'],
    ['#product/oauth/github/callback', 'SCR-AUTH-003', 'identity gate'],
    ['#product/verify-email', 'SCR-AUTH-004', 'identity gate'],
    ['#product/forgot-password', 'SCR-AUTH-005', 'identity gate'],
    ['#product/reset-password', 'SCR-AUTH-006', 'identity gate'],
    ['#product/mfa', 'SCR-AUTH-007', 'step state, not production route'],
    ['#product/invitations/accept', 'SCR-WORK-008', 'public invitation gate'],
    ['#product/workspaces', 'SCR-WORK-001', 'identity onboarding'],
    ['#product/workspaces/new', 'SCR-WORK-002', 'identity onboarding'],
    ['#product/boards', 'SCR-BOARD-001', 'workspace board chooser'],
    ['#product/account', 'SCR-ACCT-001', 'account sections + dialogs'],
    ['#product/<page>/task/<id>', 'SCR-BOARD-007', 'detail deep link over source page; invalid reverts with toast'],
    ['#product/<unknown>', 'SCR-SHELL-003', 'fallback to dashboard with toast']
  ];
  const prodRows = prodRoutes.map((r) => {
    const s = S[r.screen];
    return [r.route, r.screen, r.note, s ? s.name : '—', s ? statusCell(s.implementationBySurface.productionFrontend) : '—', s ? statusCell(s.implementationBySurface.backend) : '—'];
  });
  const protoRows = protoRoutes.map(([route, id, note]) => {
    const s = S[id];
    return [route, id, note, s ? statusCell(s.implementationBySurface.prototype) : '—'];
  });
  const demoRows = [
    ['/login', 'SCR-AUTH-001', 'Signed-out layout only; no live account administration'],
    ['/boards/b-1 and /boards/<boardId>', 'SCR-BOARD-002', 'Synthetic workspace/board, fixture tasks, checklist, notifications, chat STOMP fixture; unimplemented API returns 501'],
    ['/ (redirect)', 'SCR-BOARD-002', 'Redirects to /boards/<boardId> or /boards/b-1'],
    ['/workspaces/w-1/* (redirect)', 'SCR-WORK-001', 'Redirects to seeded workspace UUID']
  ];
  const capRows = capabilities.map((c) => [
    c.id, c.name,
    statusCell(c.backendImplementation), statusCell(c.productionFrontendImplementation),
    statusCell(c.frontendDemoImplementation), statusCell(c.galleryImplementation), statusCell(c.prototypeImplementation)
  ]);
  files['IMPLEMENTATION_MATRIX.md'] = `${generatedBanner('capabilities')}
# Implementation Matrix

> Route and surface mapping. Every production route from \`origin/develop:frontend/src/App.tsx\` and every prototype route from \`docs/component-gallery/src/product/routes.ts\` + identity routes are mapped to a logical screen. \`GALLERY\`, \`wireframes\` and \`design-review\` are listed separately and are not product routes.

## Production routes (origin/develop @ ${metadata.baseline.originDevelop.slice(0, 7)})

${table(['Route', 'Screen', 'Guard / note', 'Screen name', 'Prod FE', 'Backend'], prodRows)}

Wildcard and non-route surfaces as noted in audit 02: modals, overlays and tabs are counted at capability/screen level, not as additional routes. GlobalSearch floats when signed-in user is outside workspace shell paths; ChatPanel lazy panel is mounted for signed-in users.

## Product prototype routes (worktree @ ${mdEscape(metadata.baseline.head.slice(0, 7))} + uncommitted batch 1/1.5 changes)

${table(['Route (prefix #product/)', 'Screen', 'Variant / note', 'Prototype status'], protoRows)}

Routes documented as state, not URL: \`mfa\` (step inside /login or OAuth callback), \`first-board\` (temporary destination after board creation), and detail deep link \`#product/<page>/task/<taskId>\`.

## Frontend local demo (origin/develop frontend/demo)

${table(['Route / behavior', 'Screen', 'Note'], demoRows)}

## Capability surface matrix

${table(['ID', 'Capability', 'Backend', 'Prod FE', 'Frontend demo', 'Gallery', 'Prototype'], capRows)}

## Surfaces excluded from product route counting

| Surface | Evidence | Why excluded |
|---|---|---|
| Component Gallery routes \`#board\`, \`#dashboard\`, \`#flow/*\`, \`#compare/*\`, \`#shadcn/kibo/ai/table/feedback/mantine/overview\` | docs/component-gallery/src/App.tsx | Isolated components and variants; see SCR-ALT-002 |
| Design review \`?v=a/b/c\` | docs/design-review/index.html, app.js | Historical direction mock; only C is selected, see DEC-001/020 |
| Wireframes preview (41 frames) | docs/wireframes/devflow-wireframe-preview/index.html | Historical reference only (DEC-019); stale MISSING frames |
`;
}

// ---------------------------------------------------------------------------
// GAP_BACKLOG.md
// ---------------------------------------------------------------------------
{
  const productGaps = gaps.filter((g) => !g.restrictedDemo);
  const demoGaps = gaps.filter((g) => g.restrictedDemo);
  const lifecycleCounts = countsBy(productGaps, (g) => g.currentStatus);
  const priorityCounts = countsBy(productGaps, (g) => g.priority);
  const rows = productGaps.map((g) => [g.id, g.priority, g.module, g.title, g.currentStatus, g.recommendedNextAction, g.relatedScreenIds.join(', ') || '—', g.dependencies.join(', ') || '—']);
  const details = productGaps.map((g) => `### ${g.id} · ${g.priority} · ${mdEscape(g.title)}

- **Module:** ${g.module} · **Lifecycle:** ${g.currentStatus} · **Disposition/next action:** ${g.recommendedNextAction}
- **Finding scope:** ${mdEscape(g.findingScope)}
- **Related screens:** ${g.relatedScreenIds.join(', ') || '—'}
- **Related capabilities:** ${g.relatedCapabilityIds.join(', ') || '—'}
- **Related interactions:** ${g.relatedInteractionIds.join(', ') || '—'}
- **Original finding:** ${mdEscape(g.originalFinding)}
- **Root cause / current snapshot:** ${mdEscape(g.rootCause)}
- **Existing reusable implementation:** ${Object.keys(g.existingReusableImplementation || {}).length ? Object.entries(g.existingReusableImplementation).map(([k, v]) => `${k}: ${mdEscape(v)}`).join('; ') : '—'}
- **Priority note:** ${mdEscape(g.priorityNote)}
- **Dependencies:** ${g.dependencies.join(', ') || '—'}
- **Acceptance criteria:** ${mdEscape(g.acceptanceCriteria)}
- **Verification requirement:** ${mdEscape(g.verificationRequirement)}
- **Current evidence:** ${g.currentEvidence.map((e) => `${e.ref}:${e.path}`).join(', ')}
`);
  const demoDetails = demoGaps.map((g) => `### ${g.id} · ${g.priority} · ${mdEscape(g.title)} (restricted demo T-085)

- **Lifecycle:** ${g.currentStatus} · **Next action:** ${g.recommendedNextAction}
- **Scope:** ${mdEscape(g.findingScope)}
- **Original finding:** ${mdEscape(g.originalFinding)}
- **Root cause:** ${mdEscape(g.rootCause)}
- **Dependencies:** ${g.dependencies.join(', ') || '—'}
- **Acceptance criteria:** ${mdEscape(g.acceptanceCriteria)}
- **Verification requirement:** ${mdEscape(g.verificationRequirement)}
- **Evidence:** ${g.currentEvidence.map((e) => `${e.ref}:${e.path}`).join(', ')}
`);
  files['GAP_BACKLOG.md'] = `${generatedBanner('gaps')}
# Gap Backlog

> ${gaps.length} gap records total: ${productGaps.length} full-product gaps (GAP-001–GAP-057 plus registry-discovered GAP-059/GAP-060) and ${demoGaps.length} restricted-demo gate (GAP-058). Existing GAP-IDs, findings and history are preserved; lifecycle updates are recorded here and in \`data/gaps.json\`. A gap is not closed because a file/component exists — closing requires verification evidence.

## Lifecycle summary (full product)

${table(['Lifecycle', 'Count'], Object.entries(lifecycleCounts).sort())}

${table(['Priority', 'Count'], Object.entries(priorityCounts).sort())}

## Full-product gap index

${table(['GAP', 'Priority', 'Module', 'Title', 'Lifecycle', 'Next', 'Screens', 'Dependencies'], rows)}

## New gaps discovered during registry engineering

- **GAP-059** — design drift: prototype auth illustration responsive behavior vs production AuthLayout (DEC-017).
- **GAP-060** — design/behavior drift: prototype task title maxLength 160/comment 1500 vs production 255/5000 (DEC-023).

## Full-product gap records

${details.join('\n')}

## Restricted demo T-085 (separate gate)

${demoDetails.join('\n')}
`;
}

const checkOnly = process.argv.includes('--check');
let changed = 0;
const stale = [];
for (const [name, content] of Object.entries(files)) {
  const target = path.join(registryDir, name);
  const next = content.endsWith('\n') ? content : content + '\n';
  const prev = fs.existsSync(target) ? fs.readFileSync(target, 'utf8') : null;
  if (prev !== next) {
    changed++;
    stale.push(name);
    if (!checkOnly) fs.writeFileSync(target, next);
  }
}
if (checkOnly) {
  console.log(JSON.stringify({ check: 'markdown-in-sync', stale, ok: stale.length === 0 }));
  process.exit(stale.length ? 1 : 0);
}
console.log(JSON.stringify({ generated: Object.keys(files), changed, records: { screens: screens.length, capabilities: capabilities.length, interactions: interactions.length, decisions: decisions.length, gaps: gaps.length } }));
