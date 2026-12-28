import { useEffect, useState } from 'react';
import { listWorkspaceMembers } from '../api/boardApi';
import type { useAuth } from '../auth/AuthProvider';
import type { WorkspaceMember } from '../types/board';
import { NO_MEMBERS, type MemberDirectory } from '../utils/auditFormat';

const MAX_PAGES = 10;

/**
 * Loads the names of a workspace's members, again for every new `version`; 0 loads nothing.
 * Names are a convenience: a failure keeps what is known and marks the list as incomplete.
 */
export function useMemberDirectory(
  request: ReturnType<typeof useAuth>['request'],
  workspaceId: string,
  scope: string,
  version: number,
): MemberDirectory {
  const [state, setState] = useState<{ scope: string; directory: MemberDirectory } | null>(null);

  useEffect(() => {
    if (!version) return undefined;
    const controller = new AbortController();
    async function load() {
      const byId = new Map<string, WorkspaceMember>();
      let complete = false;
      for (let page = 0; page < MAX_PAGES && !complete; page += 1) {
        const result = await listWorkspaceMembers(request, workspaceId, '', page, controller.signal);
        for (const member of result.items) byId.set(member.userId, member);
        complete = page + 1 >= result.totalPages;
      }
      if (!controller.signal.aborted) setState({ scope, directory: { byId, complete } });
    }
    load().catch(() => {
      if (controller.signal.aborted) return;
      setState((current) => (current?.scope === scope
        ? { scope, directory: { ...current.directory, complete: false } }
        : null));
    });
    return () => controller.abort();
  }, [request, scope, version, workspaceId]);

  return state?.scope === scope ? state.directory : NO_MEMBERS;
}
