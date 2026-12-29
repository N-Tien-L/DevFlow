const POINTER = ['pointermove', 'pointerup', 'pointercancel'] as const;
const TOUCH = ['touchstart', 'touchmove'] as const;
/** Longer than the library needs to report the end of a drag. */
const AFTER_RELEASE_MS = 500;

/**
 * Lets only the finger that started a drag steer and end it. The drag library listens on the document and takes every
 * pointer, so the events of other fingers are stopped at the window, before anything else hears them.
 * Call it before other listeners are added to the window.
 */
export function onlyFinger(activator: Event | null | undefined, signal: AbortSignal): void {
  if (!activator || !('pointerId' in activator)) return;
  const { pointerId } = activator as PointerEvent;
  const over = new AbortController();
  signal.addEventListener('abort', () => over.abort(), { once: true });
  const listen = { capture: true, passive: false, signal: over.signal };
  const steer = (event: PointerEvent) => {
    if (event.pointerId !== pointerId) {
      event.stopImmediatePropagation();
      return;
    }
    // The end of the drag stops the guard. Without it (the board was left) the guard must not outlive the finger.
    if (event.type !== 'pointermove') window.setTimeout(() => over.abort(), AFTER_RELEASE_MS);
  };
  // Another finger must not scroll or zoom either: the browser would then take the first one away from the drag.
  const hold = (event: TouchEvent) => { if (event.touches.length > 1 && event.cancelable) event.preventDefault(); };
  for (const type of POINTER) window.addEventListener(type, steer, listen);
  for (const type of TOUCH) window.addEventListener(type, hold, listen);
}
