import { useEffect, useMemo, useState } from 'react';
import { listWorkspaceMembers } from '../api/boardApi';
import type { useAuth } from '../auth/AuthProvider';
import type { WorkspaceMember } from '../types/board';
import { NO_MEMBERS, memberDirectory, type MemberDirectory } from '../utils/auditFormat';

const MAX_PAGES = 10;

/**
 * Loads the names of a workspace's members, again for every new `version`; 0 loads nothing.
 * Until the list for this version is there, and after a failure, the older names stay but do not count as complete.
 */
export function useMemberDirectory(
  request: ReturnType<typeof useAuth>['request'],
  workspaceId: string,
  scope: string,
  version: number,
): MemberDirectory {
  const [state, setState] = useState<{ scope: string; version: number; directory: MemberDirectory } | null>(null);

  useEffect(() => {
    if (!version) return undefined;
    const controller = new AbortController();
    async function load() {
      const byId = new Map<string, WorkspaceMember>();
      const totals = new Set<number>();
      let last = false;
      for (let page = 0; page < MAX_PAGES && !last; page += 1) {
        const result = await listWorkspaceMembers(request, workspaceId, '', page, controller.signal);
        for (const member of result.items) byId.set(member.userId, member);
        totals.add(result.totalElements);
        last = page + 1 >= result.totalPages;
      }
      // Somebody who joins or leaves between two pages shifts the rest, and a person can be missed.
      const complete = last && totals.size === 1 && totals.has(byId.size);
      if (!controller.signal.aborted) setState({ scope, version, directory: memberDirectory(byId.values(), complete) });
    }
    load().catch(() => undefined);
    return () => controller.abort();
  }, [request, scope, version, workspaceId]);

  return useMemo(() => {
    if (state?.scope !== scope) return NO_MEMBERS;
    return state.version === version ? state.directory : { ...state.directory, complete: false };
  }, [scope, state, version]);
}
