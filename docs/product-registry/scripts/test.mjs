#!/usr/bin/env node
// Registry regressions only. Writes and synthetic Git history stay in one temporary fixture.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { git, loadCanonical, readJson, registryDir, repoRoot } from './lib.mjs';

const fixture = fs.mkdtempSync(path.join(os.tmpdir(), 'devflow-registry-'));
const parent = loadCanonical().metadata.baseline;
const relative = (file) => path.join(fixture, file);
const localRegistry = relative('docs/product-registry');
const script = (name) => path.join(localRegistry, 'scripts', `${name}.mjs`);
const digest = (value) => createHash('sha256').update(value).digest('hex');
const run = (command, args, input) => {
  const result = spawnSync(command, args, { cwd: fixture, input, maxBuffer: 64 * 1024 * 1024 });
  assert.equal(result.status, 0, result.error?.message || result.stderr?.toString());
  return result.stdout;
};
const localGit = (args, input) => run('git', args, input).toString().trimEnd();
const node = (...args) => run(process.execPath, args).toString();
const fresh = () => JSON.parse(node(script('check-stale'), '--json'));
const dataFile = (name) => path.join(localRegistry, 'data', `${name}.json`);
function mutate(file, transform, verify) {
  const original = fs.readFileSync(file);
  const value = JSON.parse(original);
  transform(value);
  fs.writeFileSync(file, JSON.stringify(value));
  try { verify(); } finally { fs.writeFileSync(file, original); }
}
function invalid(name, transform, message, label) {
  mutate(dataFile(name), transform, () => {
    node(script("generate"));
    const result = spawnSync(process.execPath, [script('validate')], { cwd: fixture, encoding: 'utf8' });
    assert.equal(result.status, 1, label);
    assert.match(JSON.parse(result.stdout).errors.join('\n'), message, label);
  });
  console.log(`PASS ${label}`);
}
const commit = (tree, previous) => localGit([
  '-c','user.name=Registry Fixture','-c','user.email=fixture@example.invalid',
  'commit-tree',tree,'-p',previous,'-m','Isolated registry test snapshot'
]);

try {
  localGit(['init','-q']);
  const objects = git(['rev-parse','--path-format=absolute','--git-path','objects']);
  fs.writeFileSync(relative('.git/objects/info/alternates'), `${objects}\n`);
  localGit(['symbolic-ref','HEAD',`refs/heads/${parent.branch}`]);
  localGit(['update-ref','HEAD',parent.head]);
  localGit(['update-ref','refs/remotes/origin/develop',parent.originDevelop]);
  localGit(['read-tree','HEAD']);
  const archive = spawnSync('git', ['archive', parent.head, 'docs/component-gallery','docs/wireframes','docs/design-review'], {
    cwd: repoRoot, maxBuffer: 64 * 1024 * 1024
  });
  assert.equal(archive.status, 0, archive.stderr.toString());
  run('tar', ['-xf','-'], archive.stdout);
  // Replay captured, uncommitted Gallery changes over the archived merge.
  for (const { path: file } of parent.relevantWorkingTreeChanges) {
    if (!/^docs\/component-gallery\/(?:tests|src)\/(?:[\w-]+\/)*[\w-]+\.(?:mjs|tsx?)$/.test(file)) continue;
    const bytes = fs.readFileSync(path.join(repoRoot, file));
    assert.equal(digest(bytes), parent.workingTreeFingerprints[file]);
    fs.mkdirSync(path.dirname(relative(file)), { recursive: true });
    fs.writeFileSync(relative(file), bytes);
  }
  fs.cpSync(registryDir, localRegistry, { recursive: true });
  assert.equal(JSON.parse(node(script('validate'))).ok, true);

  invalid('capabilities', (doc) => { doc.records[0].backendImplementation.dataBinding = []; }, /expected string, got array/, 'invalid nested binding');
  invalid('interactions', (doc) => { delete doc.records[0].implementationBySurface.gallery; }, /missing required field gallery/, 'missing required surface');
  invalid('screens', (doc) => { doc.records.push(doc.records[0]); }, /duplicate ID/, 'duplicate ID');
  invalid('interactions', (doc) => { doc.records[0].capabilityId = 'CAP-ZZZ-999'; }, /references missing capabilities/, 'broken reference');
  invalid('routes', (doc) => { doc.records = doc.records.filter((route) => route.pattern !== '#product/calendar'); }, /missing canonical prototype page #product\/calendar/, 'missing canonical route');
  invalid('decisions', (doc) => { doc.records.find((item) => item.status === 'APPROVED').approvalEvidence = []; }, /APPROVED without scoped approval/, 'approval evidence');
  invalid('screens', (doc) => { doc.records[0].verificationStatus = 'RUNTIME_VERIFIED'; }, /RUNTIME_VERIFIED without recorded runtime/, 'runtime evidence');
  invalid('capabilities', (doc) => { doc.records[0].verificationStatus = 'TEST_PASSED'; }, /TEST_PASSED without recorded test/, 'recorded test result');
  invalid('gaps', (doc) => { doc.records[0].currentStatus = 'RESOLVED'; }, /RESOLVED without recorded verification/, 'gap verification');
  invalid('capabilities', (doc) => { doc.records[0].nextAction = 'NEW'; }, /NEW without requirement and duplicate-check/, 'duplicate search evidence');
  invalid('capabilities', (doc) => { doc.records.find((cap) => cap.delivery.migrationReadiness === 'BLOCKED').delivery.migrationReadiness = 'READY'; }, /MIGRATION_READY with unresolved blocker/, 'migration blocker');

  invalid('routes', doc => { doc.records.find(r => r.pattern === '#product/calendar').screenId = 'SCR-AI-001'; }, /wrong logical screen/, 'calendar mapped to chat');
  invalid('capabilities', doc => {
    const cap = doc.records.find(r => r.id === 'CAP-RT-004');
    Object.assign(cap.delivery, { migrationReadiness: 'READY', blockerGapIds: [], approvalDecisionIds: ['DEC-005'],
      businessParity: 'VERIFIED', contractCompatibility: 'VERIFIED', mockDependencies: [], productionAdapters: [],
      evidence: [{ ref: 'worktree', path: 'docs/component-gallery/src/Board.tsx' }] });
  }, /unresolved blocker/, 'one-sided blocker removal');
  invalid('capabilities', doc => {
    const cap = doc.records.find(r => r.id === 'CAP-RT-004');
    Object.assign(cap.delivery, { migrationReadiness: 'READY', designApproval: 'APPROVED', approvalDecisionIds: ['DEC-005'] });
  }, /approval outside/, 'unrelated Kanban approval for chat');
  node(script('generate'));
  for (const [module, id] of [['board','GAP-025'],['gitci','GAP-040'],['platform','GAP-058'],['realtime','GAP-046']]) {
    assert.ok(JSON.parse(node(script('query'),'--module',module,'--json')).gaps.some(g => g.id === id), id);
  }
  console.log('PASS gap lookup across modules');
  const baseline = fresh();
  assert.equal(baseline.status, 'IN_SYNC');
  const shared = 'docs/component-gallery/src/product/onboarding/Presentation.tsx';
  assert.ok(!baseline.evidenceFreshness.staleEvidence.some(item =>
    item.id === 'SCR-WORK-001' && item.changed.includes(shared)));
  mutate(dataFile('screens'), doc => {
    const item = doc.records.find(r => r.id === 'SCR-WORK-001').verificationEvidence[0];
    assert.ok(item.fingerprints[shared]);
    item.fingerprints[shared] = '0'.repeat(64);
  }, () => {
    const changed = fresh();
    assert.equal(changed.status, 'IN_SYNC');
    assert.equal(changed.evidenceFreshness.status, 'STALE_EVIDENCE');
    assert.ok(changed.evidenceFreshness.staleEvidence.some(item =>
      item.id === 'SCR-WORK-001' && item.changed.includes(shared)));
  });
  const pending = JSON.parse(node(script('query'), '--not-applied', '--json'));
  assert.ok(!pending.items.some(item => item.id === 'UI-BOARD-007'));
  console.log('PASS shared BoardDemo and onboarding evidence');
  console.log('PASS baseline in sync with historical evidence stale');

  const file = relative('docs/component-gallery/src/sections/TaskDetail.tsx');
  const before = fs.readFileSync(file);
  fs.appendFileSync(file, '\n// Fixture source drift\n');
  const changed = fresh();
  assert.equal(changed.status, 'NEEDS_REVERIFICATION');
  assert.ok(changed.contentChanges.some((item) => item.path.endsWith('/TaskDetail.tsx')));
  console.log('PASS changed fingerprint');
  assert.ok(changed.affected.uiAssets.some((item) => item.id === 'UI-BOARD-002'));
  console.log('PASS Gallery source drift affects its asset');
  fs.writeFileSync(file, before);

  const generated = path.join(localRegistry,'PRODUCT_MAP.md');
  const markdown = fs.readFileSync(generated);
  fs.appendFileSync(generated, '\nFixture Markdown drift\n');
  const validation = spawnSync(process.execPath, [script('validate')], { cwd: fixture, encoding: 'utf8' });
  assert.equal(validation.status, 1);
  assert.match(validation.stdout, /generated Markdown validation failed/);
  fs.writeFileSync(generated, markdown);
  console.log('PASS Markdown drift');

  localGit(['update-ref','HEAD',commit(localGit(['rev-parse','HEAD^{tree}']), parent.head)]);
  const same = fresh();
  assert.equal(same.status, 'IN_SYNC');
  assert.deepEqual(same.revisionDrift, ['head']);
  console.log('PASS revision-only drift with identical source');

  localGit(['read-tree',parent.originDevelop]);
  const prodFile = 'frontend/src/components/ChatPanel.tsx';
  const oldSource = localGit(['show',`${parent.originDevelop}:${prodFile}`]);
  const newBlob = localGit(['hash-object','-w','--stdin'], oldSource + '\n// Fixture production drift\n');
  localGit(['update-index','--add','--cacheinfo',`100644,${newBlob},${prodFile}`]);
  const newOrigin = commit(localGit(['write-tree']), parent.originDevelop);
  localGit(['update-ref','refs/remotes/origin/develop',newOrigin]);
  const production = fresh();
  assert.ok(production.productionContractDrift.includes(prodFile));
  assert.ok(production.affected.screens.some((item) => item.id === 'SCR-AI-001'));
  assert.ok(production.affected.capabilities.some(item =>
    item.id === 'CAP-AI-002' && item.linkedRecords.includes('SCR-AI-001')));
  console.log('PASS production source drift affects ChatPanel records');
  localGit(['update-ref','refs/remotes/origin/develop',parent.originDevelop]);
  localGit(['read-tree','HEAD']);

  const newFile = 'docs/component-gallery/src/registry-fixture.ts';
  const source = 'export const sample = true;\n';
  fs.writeFileSync(relative(newFile), source);
  assert.ok(fresh().newRelatedFiles.includes(newFile));
  mutate(dataFile('metadata'), (doc) => {
    doc.baseline.workingTreeFingerprints[newFile] = digest(source);
  }, () => {
    assert.equal(fresh().status, 'IN_SYNC');
    localGit(['add','--',newFile]);
    localGit(['update-ref','HEAD',commit(localGit(['write-tree']), parent.head)]);
    const tracked = fresh();
    assert.equal(tracked.status, 'IN_SYNC');
    assert.deepEqual(tracked.revisionDrift, ['head']);
  });
  console.log('PASS untracked implementation becoming tracked with identical content');
  console.log('23 registry regression scenarios passed');
} finally {
  fs.rmSync(fixture, { recursive: true, force: true });
}
