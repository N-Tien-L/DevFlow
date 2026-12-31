import { useCallback } from 'react';
import { fetchCiAnalysisSettings } from '../../api/aiApi';
import { useAuth } from '../../auth/AuthProvider';
import { useLoaded } from '../../hooks/useLoaded';

export function useCiAnalysisSettings(workspaceId: string) {
  const { request } = useAuth();
  const load = useCallback((signal: AbortSignal) => fetchCiAnalysisSettings(request, workspaceId, signal), [request, workspaceId]);
  return useLoaded(load, workspaceId !== '');
}
