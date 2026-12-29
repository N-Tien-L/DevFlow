import assert from "node:assert/strict";
import test from "node:test";
import { fixtureAccess, permits, applyWorkspaceAction, readAudit, exportAudit, roleOf } from "../src/product/workspace/model.ts";

const space = (id = "devflow") => ({
  id, name: id === "devflow" ? "DevFlow" : "Studio",
  boards: [{ id: "platform", name: "Platform", columns: [] }],
  access: fixtureAccess(id),
});
const act = (workspace, action) => applyWorkspaceAction(workspace, action, Date.UTC(2026, 11, 22));

test("GAP-011 checks the current workspace role at the adapter boundary", () => {
  assert.equal(roleOf(space()), "OWNER");
  assert.equal(roleOf(space("studio")), "MEMBER");
  assert.equal(permits("ADMIN", "integrations"), true);
  for (const role of ["OWNER", "ADMIN", "MEMBER"]) {
    assert.equal(permits(role, "members"), true);
    assert.equal(permits(role, "preferences"), true);
    assert.equal(permits(role, "audit"), role !== "MEMBER");
  }
  const member = space("studio");
  assert.throws(() => act(member, { kind: "integration" }), { message: "forbidden" });
  assert.throws(() => act(member, { kind: "invite", email: "new@example.test", role: "MEMBER" }), { message: "forbidden" });
  const admin = act(space(), { kind: "simulateRole", role: "ADMIN" });
  assert.throws(() => act(admin, { kind: "invite", email: "new@example.test", role: "ADMIN" }), { message: "forbidden" });
  assert.throws(() => act(admin, { kind: "role", memberId: "sample-2", role: "ADMIN" }), { message: "forbidden" });
  assert.doesNotThrow(() => act(admin, { kind: "invite", email: "new@example.test", role: "MEMBER" }));
});

test("GAP-012 validates invites and keeps exactly one owner after transfer", () => {
  const initial = space();
  assert.throws(() => act(initial, { kind: "invite", email: "invalid", role: "MEMBER" }), { message: "invalid-email" });
  const invited = act(initial, { kind: "invite", email: "New@example.test", role: "ADMIN" });
  const invite = invited.access.invitations.find(item => item.email === "new@example.test");
  assert.equal(invite.role, "ADMIN");
  assert.throws(() => act(invited, { kind: "invite", email: "new@example.test", role: "MEMBER" }), { message: "duplicate" });
  assert.throws(() => applyWorkspaceAction(invited, { kind: "revoke", invitationId: invite.id }, invite.expiresAt), { message: "expired" });
  const revoked = act(invited, { kind: "revoke", invitationId: invite.id });
  assert.equal(revoked.access.invitations.find(item => item.id === invite.id).status, "REVOKED");
  assert.throws(() => act(initial, { kind: "remove", memberId: "self" }), { message: "invalid-target" });
  assert.equal(act(initial, { kind: "role", memberId: "sample-2", role: "ADMIN" }).access.members.find(m => m.id === "sample-2").role, "ADMIN");
  assert.equal(act(initial, { kind: "remove", memberId: "sample-2" }).access.members.some(m => m.id === "sample-2"), false);
  const moved = act(initial, { kind: "transfer", memberId: "sample-2" });
  assert.deepEqual(moved.access.members.filter(m => m.role === "OWNER").map(m => m.id), ["sample-2"]);
  assert.equal(roleOf(moved), "ADMIN");
  assert.throws(() => act(moved, { kind: "remove", memberId: "sample-1" }), { message: "forbidden" });
});

test("GAP-013 validates ownership, workspace board and exact name before mock erasure", () => {
  const initial = space();
  assert.throws(() => act(initial, { kind: "settings", name: "DevFlow", defaultBoardId: "design" }), { message: "invalid-board" });
  const updated = act(initial, { kind: "settings", name: "Platform Team", defaultBoardId: "platform" });
  assert.equal(updated.name, "Platform Team");
  assert.equal(updated.access.defaultBoardId, "platform");
  assert.throws(() => act(updated, { kind: "delete", name: "platform team" }), { message: "name-mismatch" });
  assert.throws(() => act(updated, { kind: "delete", name: "Platform Team", unavailable: true }), { message: "erasure-unavailable" });
  assert.throws(() => act(space("studio"), { kind: "delete", name: "Studio" }), { message: "forbidden" });
  assert.equal(act(updated, { kind: "delete", name: "Platform Team" }), null);
});

test("GAP-014 exports the whole filtered sample and denies unauthorized or failed requests", () => {
  const initial = space();
  const filters = { source: "AUTH", action: "WORKSPACE_SETTINGS_UPDATED", actor: "self", from: "2026-12-15", to: "2026-12-22" };
  const first = readAudit(initial, filters, 0);
  const next = readAudit(initial, filters, 1);
  assert.equal(first.total, 4);
  assert.equal(first.events.length, 3);
  assert.equal(next.events.length, 1);
  const json = JSON.parse(exportAudit(initial, filters, "json"));
  assert.deepEqual(json.map(item => item.id), [...first.events, ...next.events].map(item => item.id));
  const csv = exportAudit(initial, filters, "csv");
  assert.equal(csv.trim().split("\n").length, 5);
  for (const item of json) assert.match(csv, new RegExp(item.id));
  assert.throws(() => exportAudit(initial, filters, "csv", "busy"), { message: "busy" });
  assert.throws(() => exportAudit(initial, filters, "json", "limit"), { message: "limit" });
  assert.throws(() => exportAudit(space("studio"), {}, "csv"), { message: "forbidden" });
  assert.throws(() => readAudit(initial, { from: "2026-12-30", to: "2026-12-01" }, 0), { message: "invalid-range" });
});
