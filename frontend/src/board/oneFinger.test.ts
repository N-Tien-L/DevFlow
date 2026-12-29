// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { onlyFinger } from './oneFinger';

const pointer = (type: string, pointerId: number) => new PointerEvent(type, { pointerId, bubbles: true, cancelable: true });
const touch = (count: number) => Object.assign(new Event('touchmove', { bubbles: true, cancelable: true }), { touches: Array(count) });

describe('onlyFinger', () => {
  let drag: AbortController;
  let heard: string[];
  let listeners: AbortController;

  beforeEach(() => {
    vi.useFakeTimers();
    drag = new AbortController();
    heard = [];
    listeners = new AbortController();
    // The drag library listens on the document, the board on the window.
    for (const type of ['pointermove', 'pointerup', 'pointercancel']) {
      document.addEventListener(type, (event) => heard.push(`${type} ${(event as PointerEvent).pointerId}`), { capture: true, signal: listeners.signal });
    }
  });
  afterEach(() => { drag.abort(); listeners.abort(); vi.useRealTimers(); });

  it('keeps the moves and the release of another finger away from the drag', () => {
    onlyFinger(pointer('pointerdown', 4), drag.signal);
    const board = vi.fn();
    window.addEventListener('pointerup', board, { capture: true, signal: drag.signal });
    for (const type of ['pointermove', 'pointerup', 'pointercancel']) document.body.dispatchEvent(pointer(type, 5));
    expect(heard).toEqual([]);
    expect(board).not.toHaveBeenCalled();
    document.body.dispatchEvent(pointer('pointermove', 4));
    document.body.dispatchEvent(pointer('pointerup', 4));
    expect(heard).toEqual(['pointermove 4', 'pointerup 4']);
    expect(board).toHaveBeenCalledTimes(1);
  });

  it('lets everything through once the drag is over, also when nobody reported its end', () => {
    onlyFinger(pointer('pointerdown', 4), drag.signal);
    drag.abort();
    document.body.dispatchEvent(pointer('pointerup', 5));
    onlyFinger(pointer('pointerdown', 6), new AbortController().signal);
    document.body.dispatchEvent(pointer('pointerup', 6));
    vi.advanceTimersByTime(1000);
    document.body.dispatchEvent(pointer('pointerup', 7));
    expect(heard).toEqual(['pointerup 5', 'pointerup 6', 'pointerup 7']);
  });

  it('does not let two fingers scroll or zoom', () => {
    onlyFinger(pointer('pointerdown', 4), drag.signal);
    const [one, two] = [touch(1), touch(2)];
    document.body.dispatchEvent(one);
    document.body.dispatchEvent(two);
    expect([one.defaultPrevented, two.defaultPrevented]).toEqual([false, true]);
  });

  it('does nothing for a drag with the keyboard', () => {
    onlyFinger(new KeyboardEvent('keydown'), drag.signal);
    document.body.dispatchEvent(pointer('pointerup', 5));
    expect(heard).toEqual(['pointerup 5']);
  });
});
