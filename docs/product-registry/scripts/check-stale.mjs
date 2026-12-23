#!/usr/bin/env node
import fs from 'node:fs';
import path from 'node:path';
import { createHash } from 'node:crypto';
import { git, loadRegistry, repoRoot } from './lib.mjs';

const galleryRoot = 'docs/component-gallery/';
const { metadata, ...registry } = loadRegistry();
const baseline = metadata.baseline;
const current = {
  branch: git(['branch', '--show-current']),
  head: git(['rev-parse', 'HEAD']),
  originDevelop: git(['rev-parse', 'origin/develop'])
};
const fromGit = (args) => {
  const result = git(args);
  if (result === null) throw new Error(`Could not read Git state with git ${args[0]}`);
  return result.split('\0').filter(Boolean);
};
const relevantGalleryPath = (file) => file.startsWith(galleryRoot) &&
  !['README.md','PROTOTYPE_REGISTRY.md'].includes(file.slice(galleryRoot.length)) &&
  !/^(node_modules|dist|\.coord|\.vite|test-results|playwright-report)\//.test(file.slice(galleryRoot.length));
const saved = baseline.workingTreeFingerprints;
const fingerprint = (file) => {
  try {
    return createHash('sha256').update(fs.readFileSync(path.join(repoRoot, file))).digest('hex');
  } catch (error) {
    if (['ENOENT','EISDIR'].includes(error.code)) return null;
    throw error;
  }
};

try {
  if (!current.head || !current.originDevelop) throw new Error('Current Git revisions unavailable');
  const revisions = ['branch','head','originDevelop'].filter((key) => baseline[key] !== current[key]);
  const developPaths = ['frontend/src/','frontend/demo/','backend/','openspec/'];
  const productionChanges = fromGit([
    'diff','--name-only','--no-renames','-z',baseline.originDevelop,current.originDevelop,'--',...developPaths
  ]);
  const changedDesignDocs = fromGit([
    'diff','--name-only','--no-renames','-z',baseline.originDevelop,current.originDevelop,'--',
    'docs/PRODUCT_SPEC.md','docs/ARCHITECTURE.md','docs/IMPLEMENTATION_PLAN.md'
  ]);
  const galleryAtBaseline = new Set(fromGit(['ls-tree','-r','--name-only','-z',baseline.head,'--',galleryRoot]));
  const nowInGallery = fromGit(['ls-files','--cached','--others','--exclude-standard','-z','--',galleryRoot]);
  const newRelatedFiles = [...new Set(nowInGallery)].filter((file) =>
    relevantGalleryPath(file) && !galleryAtBaseline.has(file) && !Object.hasOwn(saved,file) && fingerprint(file));
  const removedGalleryFiles = [...galleryAtBaseline].filter((file) =>
    relevantGalleryPath(file) && !Object.hasOwn(saved,file) && !fingerprint(file));
  const contentChanges = Object.entries(saved).flatMap(([file, before]) => {
    const after = fingerprint(file);
    return after !== before ? [{ path: file, before, after }] : [];
  });
  const changedLocal = new Set([...contentChanges.map(({ path: file }) => file), ...newRelatedFiles, ...removedGalleryFiles]);
  const changedProduction = new Set([...productionChanges, ...changedDesignDocs]);
  const hits = (file, changes) => {
    const clean = file?.split('#')[0];
    return clean ? [...changes].filter((changed) => changed === clean || changed.startsWith(`${clean}/`)) : [];
  };
  function collectPaths(value) {
    if (Array.isArray(value)) return value.flatMap(collectPaths);
    if (!value || typeof value !== 'object') return [];
    if (value.path && value.ref) return value.ref === 'develop' ? hits(value.path, changedProduction) : hits(value.path, changedLocal);
    return Object.values(value).flatMap(collectPaths);
  }
  const affected = {};
  const affectedById = new Map();
  for (const [group, records] of Object.entries(registry)) {
    affected[group] = [];
    for (const record of records) {
      const direct = new Set([
        ...collectPaths(record),
        ...[...(record.sourceFiles ?? []), ...(record.specReferences ?? []), ...(record.testReferences ?? []),
          ...(record.affectedComponents ?? []), ...(record.wireframeReferences ?? []), ...(record.designReferences ?? []),
          record.productionEquivalent].filter((file) => typeof file === 'string').flatMap((file) =>
          [...hits(file, changedProduction), ...hits(file, changedLocal)])
      ]);
      if (direct.size) affectedById.set(record.id, direct);
    }
  }
  // Evaluate forward and reverse relationships from the directly affected records.
  // One relationship hop keeps shared shell changes from making every capability appear verified or stale.
  const linked = new Map();
  function link(left, right) {
    if (!left || !right) return;
    if (!linked.has(left)) linked.set(left, new Set());
    if (!linked.has(right)) linked.set(right, new Set());
    linked.get(left).add(right);
    linked.get(right).add(left);
  }
  for (const records of Object.values(registry)) {
    for (const record of records) {
      const fields = ['screenIds','relatedScreenIds','affectedScreenIds','capabilityIds','relatedCapabilityIds',
        'interactionIds','relatedInteractionIds','decisionIds','relatedDecisionIds','dependencies'];
      const references = fields.flatMap((key) => record[key] || []);
      references.push(record.screenId, record.capabilityId, record.parentScreenId);
      for (const target of references) link(record.id, target);
    }
  }
  const staleEvidence = [];
  for (const [group, records] of Object.entries(registry)) {
    for (const record of records) {
      const direct = affectedById.get(record.id) || new Set();
      const related = [...(linked.get(record.id) || [])].filter((target) => affectedById.has(target));
      if (direct.size || related.length) affected[group].push({ id: record.id, paths: [...direct], linkedRecords: related });
      for (const item of [...(record.verificationEvidence || []), ...(record.resolutionEvidence || [])]) {
        const changed = Object.entries(item.fingerprints || {}).flatMap(([file, original]) => {
          const useProduction = item.surface === 'backend' || item.surface === 'productionFrontend';
          const blob = useProduction && git(['show', `${current.originDevelop}:${file}`], { encoding: null });
          const observed = useProduction ? blob && createHash('sha256').update(blob).digest('hex') : fingerprint(file);
          return observed !== original ? [file] : [];
        });
        if (changed.length) staleEvidence.push({ id: record.id, surface: item.surface, changed, reference: item.path });
      }
    }
  }
  const prototypeSourceDrift = [...changedLocal].filter((file) => file.startsWith(galleryRoot));
  const designDecisionDrift = registry.decisions.filter((item) => item.driftStatus !== 'NOT_ASSESSED').map((item) => item.id);
  const status = changedLocal.size || changedProduction.size ? 'NEEDS_REVERIFICATION' : 'IN_SYNC';
  const report = {
    ok: true,
    status,
    baseline: { branch: baseline.branch, head: baseline.head, originDevelop: baseline.originDevelop },
    current,
    revisionDrift: revisions,
    productionContractDrift: productionChanges,
    prototypeSourceDrift,
    changedDesignSources: [...changedDesignDocs, ...changedLocal].filter((file) =>
      /DESIGN_SYSTEM|COMPONENT_DECISIONS|docs\/design-review/.test(file) || changedDesignDocs.includes(file)),
    recordedDesignDrift: designDecisionDrift,
    evidenceFreshness: { status: staleEvidence.length ? 'STALE_EVIDENCE' : 'NO_FINGERPRINT_DRIFT_FOUND', staleEvidence },
    contentChanges, newRelatedFiles, removedGalleryFiles,
    affectedCounts: Object.fromEntries(Object.entries(affected).map(([group, records]) => [group, records.length])),
    affected
  };
  if (process.argv.includes('--json')) console.log(JSON.stringify(report, null, 2));
  else {
    console.log(`Baseline ${status} · revision fields changed ${revisions.length}`);
    console.log(`Production paths changed ${productionChanges.length} · preview paths changed ${prototypeSourceDrift.length}`);
    console.log(`Evidence ${report.evidenceFreshness.status} · affected evidence records ${staleEvidence.length}`);
    console.log('Affected:', JSON.stringify(report.affectedCounts));
  }
} catch (error) {
  console.error(error.message);
  process.exitCode = 1;
}
