declare global {
  interface ImportMetaEnv {
    readonly VITE_SPLIT_STACK?: string;
  }
}

/**
 * `Dockerfile.split` sets VITE_SPLIT_STACK. There a deletion ends access at once, but the other services erase their
 * data a little later.
 */
export function isSplitStack(): boolean {
  return import.meta.env.VITE_SPLIT_STACK === 'true';
}
