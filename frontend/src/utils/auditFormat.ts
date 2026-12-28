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

/** Known names by user ID, no two alike. Only a `complete` one is the exact list of the current members. */
export interface MemberDirectory {
  names: ReadonlyMap<string, string>;
  complete: boolean;
}

export const NO_MEMBERS: MemberDirectory = { names: new Map(), complete: false };

/** Where the groups of a user ID end; the last step is the whole ID. */
const ID_STEPS = [0, 8, 13, 18, 23, Infinity];

/** People with the same label get as much of their ID as makes them differ, also from somebody whose real name looks like that. */
export function memberDirectory(members: Iterable<WorkspaceMember>, complete: boolean): MemberDirectory {
  const byId = new Map([...members].map(({ userId, fullName }) => [userId, fullName]));
  const steps = new Map<string, number>();
  for (;;) {
    const names = new Map([...byId].map(([id, name]) => {
      const step = steps.get(id) ?? 0;
      return [id, step ? `${name} (${id.slice(0, ID_STEPS[step])})` : name];
    }));
    const owners = new Map<string, string[]>();
    for (const [id, label] of names) owners.set(label, [...(owners.get(label) ?? []), id]);
    const alike = [...owners.values()].filter((ids) => ids.length > 1).flat()
      .filter((id) => (steps.get(id) ?? 0) < ID_STEPS.length - 1);
    if (alike.length === 0) return { names, complete };
    for (const id of alike) steps.set(id, (steps.get(id) ?? 0) + 1);
  }
}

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
  // Only the complete list, read at once, proves that somebody left.
  return members.names.get(item.actorId) ?? t(members.complete ? 'audit.actorFormer' : 'audit.actorUnknown');
}

export function auditResourceLabel(item: Pick<AuditLogItem, 'resourceType' | 'resourceId'>, members: MemberDirectory, t: Translate): string {
  const key = Object.hasOwn(RESOURCES, item.resourceType) ? RESOURCES[item.resourceType] : undefined;
  const label = key ? t(key) : item.resourceType;
  const member = item.resourceType === 'MEMBER' && item.resourceId ? members.names.get(item.resourceId) : undefined;
  return member ? `${label}: ${member}` : label;
}

export function memberChoices(members: MemberDirectory): { id: string; label: string }[] {
  return [...members.names]
    .map(([id, label]) => ({ id, label }))
    .sort((left, right) => left.label.localeCompare(right.label, 'vi'));
}
