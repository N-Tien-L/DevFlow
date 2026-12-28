declare global {
  interface ImportMetaEnv {
    readonly VITE_SPLIT_STACK?: string;
  }
}

/** Features whose routes the gateway of the split stack keeps closed. */
export type SplitClosedFeature =
  | 'accountDeletion'
  | 'workspaceDeletion'
  | 'boardDeletion'
  | 'columnDeletion'
  | 'taskDeletion'
  | 'auditLog';

const CLOSED_IN_SPLIT: ReadonlySet<SplitClosedFeature> = new Set<SplitClosedFeature>([
  'accountDeletion',
  'workspaceDeletion',
  'boardDeletion',
  'columnDeletion',
  'taskDeletion',
  'auditLog',
]);

/**
 * Only decides what the UI offers; the gateway refuses the routes on its own.
 * `Dockerfile.split` sets VITE_SPLIT_STACK. Every other build has all features.
 */
export function isFeatureAvailable(feature: SplitClosedFeature): boolean {
  return import.meta.env.VITE_SPLIT_STACK !== 'true' || !CLOSED_IN_SPLIT.has(feature);
}
