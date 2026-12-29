import type { MessageKey } from '../i18n/I18nProvider';

const roleLabels = new Map<string, MessageKey>([
  ['OWNER', 'shell.owner'],
  ['ADMIN', 'shell.admin'],
  ['MEMBER', 'shell.member'],
]);

export function workspaceRoleLabel(role: string, t: (key: MessageKey) => string) {
  const key = roleLabels.get(role);
  return key ? t(key) : role;
}
