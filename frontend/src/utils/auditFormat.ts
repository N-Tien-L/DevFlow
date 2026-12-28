import type { MessageKey } from '../i18n/messages.vi';
import { AUDIT_AUTH_ACTIONS, AUDIT_BOARD_ACTIONS, type AuditAction, type AuditLogItem } from '../types/audit';
import type { WorkspaceMember } from '../types/board';
import type { Translate } from './translate';

const ACTIONS: ReadonlySet<string> = new Set([...AUDIT_AUTH_ACTIONS, ...AUDIT_BOARD_ACTIONS]);

const RESOURCES: Record<string, MessageKey> = {
  WORKSPACE: 'audit.resource.WORKSPACE',
  MEMBER: 'audit.resource.MEMBER',
  INVITATION: 'audit.resource.INVITATION',
  BOARD: 'audit.resource.BOARD',
  COLUMN: 'audit.resource.COLUMN',
  TASK: 'audit.resource.TASK',
};

/** Names of the current members. `complete` is false when some members may be missing from it. */
export interface MemberDirectory {
  byId: ReadonlyMap<string, WorkspaceMember>;
  complete: boolean;
}

export const NO_MEMBERS: MemberDirectory = { byId: new Map(), complete: false };

/** An action this build does not know keeps its code, so a newer server never shows an empty cell. */
export function auditActionLabel(action: string, t: Translate): string {
  return ACTIONS.has(action) ? t(`audit.action.${action as AuditAction}`) : action;
}

export function auditSourceLabel(source: string, t: Translate): string {
  if (source === 'AUTH') return t('audit.sourceAuth');
  return source === 'BOARD' ? t('audit.sourceBoard') : source;
}

export function auditActorLabel(item: Pick<AuditLogItem, 'actorKind' | 'actorId'>, members: MemberDirectory, t: Translate): string {
  if (item.actorKind === 'SYSTEM_GIT') return t('audit.actorSystem');
  if (item.actorKind === 'DELETED_USER') return t('audit.actorDeleted');
  if (!item.actorId) return item.actorKind;
  // Only a complete list proves that somebody left.
  return members.byId.get(item.actorId)?.fullName ?? t(members.complete ? 'audit.actorFormer' : 'audit.actorUnknown');
}

export function auditResourceLabel(item: Pick<AuditLogItem, 'resourceType' | 'resourceId'>, members: MemberDirectory, t: Translate): string {
  const key = Object.hasOwn(RESOURCES, item.resourceType) ? RESOURCES[item.resourceType] : undefined;
  const label = key ? t(key) : item.resourceType;
  const member = item.resourceType === 'MEMBER' && item.resourceId ? members.byId.get(item.resourceId) : undefined;
  return member ? `${label}: ${member.fullName}` : label;
}

/** People with the same name get the start of their ID, so that the choices can be told apart. */
export function memberChoices(members: MemberDirectory): { id: string; label: string }[] {
  const all = [...members.byId.values()];
  const count = new Map<string, number>();
  for (const { fullName } of all) count.set(fullName, (count.get(fullName) ?? 0) + 1);
  return all
    .map(({ userId, fullName }) => ({ id: userId, label: (count.get(fullName) ?? 0) > 1 ? `${fullName} (${userId.slice(0, 8)})` : fullName }))
    .sort((left, right) => left.label.localeCompare(right.label, 'vi'));
}
