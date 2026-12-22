import { useLayoutEffect } from 'react';
import { flushSync } from 'react-dom';

export function usePageLifecycle(onHide: () => void, onRestore?: () => void) {
  useLayoutEffect(() => {
    // Commit removals before the browser can preserve the document in its back-forward cache.
    const hide = () => flushSync(onHide);
    const show = (event: PageTransitionEvent) => {
      if (event.persisted) onRestore?.();
    };
    window.addEventListener('pagehide', hide);
    if (onRestore) window.addEventListener('pageshow', show);
    return () => {
      window.removeEventListener('pagehide', hide);
      window.removeEventListener('pageshow', show);
    };
  }, [onHide, onRestore]);
}
