declare global {
  interface ImportMetaEnv {
    readonly VITE_SPLIT_STACK?: string;
  }
}

/** Features whose routes the gateway of the split stack keeps closed. */
export type SplitClosedFeature = 'accountDeletion';

const CLOSED_IN_SPLIT: ReadonlySet<SplitClosedFeature> = new Set<SplitClosedFeature>([
  'accountDeletion',
]);

/**
 * Only decides what the UI offers; the gateway refuses the routes on its own.
 * `Dockerfile.split` sets VITE_SPLIT_STACK. Every other build has all features.
 */
export function isFeatureAvailable(feature: SplitClosedFeature): boolean {
  return !isSplitStack() || !CLOSED_IN_SPLIT.has(feature);
}

/** There a deletion ends access at once, but the other services erase their data a little later. */
export function isSplitStack(): boolean {
  return import.meta.env.VITE_SPLIT_STACK === 'true';
}
