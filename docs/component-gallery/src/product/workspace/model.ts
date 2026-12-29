import type { WorkspaceFixture } from "../identity/contract";

export type Role = "OWNER" | "ADMIN" | "MEMBER";
type Member = { id: string; name: string; role: Role };
type Invite = { id: string; email: string; role: Exclude<Role, "OWNER">; expiresAt: number; status: "PENDING" | "REVOKED" };
type AuditEvent = { id: string; source: "AUTH" | "BOARD"; actor: string; action: string; occurredAt: string };
export type Access = { members: Member[]; invitations: Invite[]; audit: AuditEvent[]; defaultBoardId: string | null };
export type AuditFilters = { source?: string; actor?: string; action?: string; from?: string; to?: string };
export type WorkspaceAction =
  | { kind: "invite"; email: string; role: Exclude<Role, "OWNER"> }
  | { kind: "revoke"; invitationId: string }
  | { kind: "role"; memberId: string; role: Exclude<Role, "OWNER"> }
  | { kind: "remove"; memberId: string }
  | { kind: "transfer"; memberId: string }
  | { kind: "settings"; name: string; defaultBoardId: string | null }
  | { kind: "delete"; name: string; unavailable?: boolean }
  | { kind: "integration" }
  | { kind: "simulateRole"; role: Role }
  | { kind: "simulateAccessLoss" };
type Permission = "members" | "preferences" | "integrations" | "invite" | "manageMembers" | "settings" | "delete" | "audit";
export const self = "self";
const day = 86400000;
export const auditPageSize = 3;

export function fixtureAccess(id: string): Access {
  const studio = id === "studio";
  return {
    members: [
      { id: self, name: "Alex Morgan", role: studio ? "MEMBER" : "OWNER" },
      { id: "sample-1", name: "Sample Administrator", role: studio ? "OWNER" : "ADMIN" },
      ...[2, 3, 4, 5].map(number => ({ id: "sample-" + number, name: "Sample Member " + number, role: "MEMBER" as const })),
    ],
    invitations: [
      { id: "pending", email: "pending@example.test", role: "MEMBER", status: "PENDING", expiresAt: Date.UTC(2099, 11, 30) },
      { id: "expired", email: "expired@example.test", role: "MEMBER", status: "PENDING", expiresAt: Date.UTC(2020, 0, 1) },
    ],
    defaultBoardId: null,
    audit: Array.from({ length: 8 }, (_, index) => ({
      id: id + "-event-" + (index + 1),
      source: index % 2 === 0 ? "AUTH" : "BOARD",
      actor: index % 2 === 0 ? self : "sample-1",
      action: index % 2 === 0 ? "WORKSPACE_SETTINGS_UPDATED" : "BOARD_UPDATED",
      occurredAt: new Date(Date.UTC(2026, 11, 22 - index)).toISOString(),
    })),
  };
}

export function roleOf(workspace?: WorkspaceFixture) {
  return workspace?.access?.members.find(member => member.id === self)?.role;
}

export function permits(role: Role | undefined, permission: Permission) {
  if (!role) return false;
  if (permission === "members" || permission === "preferences") return true;
  if (permission === "manageMembers" || permission === "delete") return role === "OWNER";
  return role === "OWNER" || role === "ADMIN";
}

function fail(code: string): never {
  throw new Error(code);
}
export function invitationStatus(invite: Invite, now = Date.now()) {
  return invite.status === "PENDING" && invite.expiresAt <= now ? "EXPIRED" : invite.status;
}

const authActions = {
  invite: "WORKSPACE_INVITATION_CREATED", revoke: "WORKSPACE_INVITATION_REVOKED",
  role: "WORKSPACE_MEMBER_ROLE_CHANGED", transfer: "WORKSPACE_OWNERSHIP_TRANSFERRED",
  remove: "WORKSPACE_MEMBER_REMOVED", settings: "WORKSPACE_SETTINGS_UPDATED",
};

export function applyWorkspaceAction(workspace: WorkspaceFixture | undefined, action: WorkspaceAction, now = Date.now()): WorkspaceFixture | null {
  const role = roleOf(workspace);
  if (!workspace?.access || !role) fail("forbidden");
  const access = workspace.access;
  const update = (changes: Partial<Access>, event: keyof typeof authActions, name = workspace.name) => ({
    ...workspace, name, access: {
      ...access, ...changes,
      audit: [{ id: workspace.id + "-event-" + (access.audit.length + 1), source: "AUTH" as const,
        action: authActions[event], actor: self, occurredAt: new Date(now).toISOString() }, ...access.audit],
    },
  });

  switch (action.kind) {
    case "simulateAccessLoss":
      return null;
    case "simulateRole": {
      if (role === action.role) return workspace;
      const owner = access.members.find(member => member.role === "OWNER");
      const replacement = access.members.find(member => member.id !== self && member.role === "ADMIN")
        ?? access.members.find(member => member.id !== self);
      if (!replacement) fail("invalid-target");
      const members = access.members.map(member => {
        if (member.id === self) return { ...member, role: action.role };
        if (role === "OWNER" && member.id === replacement.id) return { ...member, role: "OWNER" as const };
        if (action.role === "OWNER" && member.id === owner?.id) return { ...member, role: "ADMIN" as const };
        return member;
      });
      return { ...workspace, access: { ...access, members } };
    }
    case "integration":
      if (!permits(role, "integrations")) fail("forbidden");
      return workspace;
    case "invite": {
      if (!permits(role, "invite") || (action.role !== "MEMBER" && !(role === "OWNER" && action.role === "ADMIN"))) fail("forbidden");
      const email = action.email.trim().toLowerCase();
      if (email.length > 254 || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) fail("invalid-email");
      if (email === "alex@example.test" || access.invitations.some(item => item.email === email && invitationStatus(item, now) === "PENDING")) fail("duplicate");
      const invite: Invite = { id: "invite-" + (access.invitations.length + 1), email, role: action.role,
        expiresAt: now + 7 * day, status: "PENDING" };
      return update({ invitations: [invite, ...access.invitations] }, "invite");
    }
    case "revoke": {
      if (!permits(role, "invite")) fail("forbidden");
      const invitation = access.invitations.find(item => item.id === action.invitationId);
      if (!invitation || invitation.status === "REVOKED") fail("invalid-target");
      if (invitationStatus(invitation, now) === "EXPIRED") fail("expired");
      return update({ invitations: access.invitations.map(item => item === invitation ? { ...item, status: "REVOKED" } : item) }, "revoke");
    }
    case "role":
    case "remove":
    case "transfer": {
      if (!permits(role, "manageMembers")) fail("forbidden");
      const target = access.members.find(member => member.id === action.memberId);
      if (!target || target.id === self || target.role === "OWNER") fail("invalid-target");
      if (action.kind === "role" && action.role !== "ADMIN" && action.role !== "MEMBER") fail("invalid-target");
      const members = action.kind === "remove" ? access.members.filter(member => member !== target)
        : access.members.map(member => {
          if (member === target) return { ...member, role: action.kind === "transfer" ? "OWNER" as const : action.role };
          if (action.kind === "transfer" && member.id === self) return { ...member, role: "ADMIN" as const };
          return member;
        });
      return update({ members }, action.kind);
    }
    case "settings": {
      if (!permits(role, "settings")) fail("forbidden");
      const name = action.name.normalize("NFC").trim();
      if (!name || name.length > 100) fail("invalid-name");
      if (action.defaultBoardId !== null && !workspace.boards.some(board => board.id === action.defaultBoardId && !board.archived)) fail("invalid-board");
      return update({ defaultBoardId: action.defaultBoardId }, "settings", name);
    }
    case "delete":
      if (!permits(role, "delete")) fail("forbidden");
      if (action.name.normalize("NFC") !== workspace.name.normalize("NFC")) fail("name-mismatch");
      if (action.unavailable) fail("erasure-unavailable");
      return null;
  }
}

function filteredAudit(workspace: WorkspaceFixture | undefined, filters: AuditFilters) {
  if (!workspace?.access || !permits(roleOf(workspace), "audit")) fail("forbidden");
  const { source, actor, action, from, to } = filters;
  if (from && to && from > to) fail("invalid-range");
  return workspace.access.audit.filter(event => {
    const date = event.occurredAt.slice(0, 10);
    return (!source || event.source === source) && (!actor || event.actor === actor)
      && (!action || event.action === action) && (!from || date >= from) && (!to || date <= to);
  }).sort((left, right) => right.occurredAt.localeCompare(left.occurredAt));
}

export function readAudit(workspace: WorkspaceFixture | undefined, filters: AuditFilters, page: number) {
  const events = filteredAudit(workspace, filters);
  return { total: events.length, events: events.slice(page * auditPageSize, (page + 1) * auditPageSize) };
}

export function exportAudit(workspace: WorkspaceFixture | undefined, filters: AuditFilters, format: "csv" | "json",
  scenario: "ready" | "busy" | "limit" | "forbidden" = "ready") {
  const events = filteredAudit(workspace, filters);
  if (scenario !== "ready") fail(scenario);
  if (format === "json") return JSON.stringify(events, null, 2);
  const columns = ["id", "source", "actor", "action", "occurredAt"] as const;
  const quote = (value: string) => '"' + value.replaceAll('"', '""') + '"';
  return [columns.join(","), ...events.map(event => columns.map(key => quote(event[key])).join(","))].join("\r\n") + "\r\n";
}

export function sampleWorkspaces(): WorkspaceFixture[] {
  return [
    { id: "devflow", access: fixtureAccess("devflow"), name: "DevFlow", boards: [
      { id: "platform", name: "Platform", sample: "core", columns: [] },
      { id: "mobile", name: "Mobile", sample: "mobile", columns: [] },
    ] },
    { id: "studio", access: fixtureAccess("studio"), name: "Studio", boards: [
      { id: "design", name: "Design", sample: "studio", columns: [] },
    ] },
  ];
}
